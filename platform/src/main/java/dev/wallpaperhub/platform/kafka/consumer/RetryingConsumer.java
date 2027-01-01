package dev.wallpaperhub.platform.kafka.consumer;

import dev.wallpaperhub.platform.kafka.EventPublisher;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * A consumer with the retry topics and the dead-letter topic of README 5.6. One thread reads each {@code <topic>}, {@code <topic>.retry.1} and
 * {@code <topic>.retry.2} of {@link ConsumerSettings#topics()} in the group of the settings; the offset of a record is committed only after the record has been
 * handled <em>or</em> handed on:
 * <ul>
 *   <li>handled: the {@link EventHandler} returned;
 *   <li>a {@link RetryableException} goes to the next retry topic with a {@code retry-after} header, and from {@code .retry.2} to the dead-letter topic;
 *   <li>a {@link PermanentException} goes straight to {@code <topic>.dlq}, with the error in a header.
 * </ul>
 * A retry record that is not due yet makes the thread wait (the delays are seconds, far below {@code max.poll.interval.ms}). If even the hand-over fails (Kafka is
 * away), nothing is committed, the consumer goes back to its last committed offsets and tries again a few seconds later.
 *
 * <p>The retry topics are shared: every service that reads a base topic (account and catalog both read {@code media.asset.processed.v1}) also reads its
 * {@code .retry.1} and {@code .retry.2}, each in its own group. A record that is handed on therefore carries the group that failed in a
 * {@value #GROUP_HEADER} header, and the other groups leave it alone: a failure of one service is retried by that service only. A retry record without the
 * header (written before it existed) is still tried by every group.
 */
public class RetryingConsumer implements SmartLifecycle {

    /** The header of a retry or dead-letter record that names the consumer group that failed with it. */
    static final String GROUP_HEADER = "consumer-group";

    private static final Logger LOG = LoggerFactory.getLogger(RetryingConsumer.class);
    private static final int LAST_RETRY = 2;
    private static final Duration PAUSE_AFTER_FAILURE = Duration.ofSeconds(5);
    private static final Duration LAG_INTERVAL = Duration.ofSeconds(10);
    private static final Duration LAG_TIMEOUT = Duration.ofSeconds(5);

    private final ConsumerSettings settings;
    private final EventHandler handler;
    private final EventPublisher publisher;
    private final Clock clock;
    private final LagListener lagListener;
    private final Supplier<Consumer<byte[], byte[]>> consumers;
    private final Duration pauseAfterFailure;

    private volatile boolean running;
    private volatile Consumer<byte[], byte[]> active;
    private Thread thread;
    private Instant lagMeasuredAt; // only the consumer thread reads and writes it

    public RetryingConsumer(
            ConsumerSettings settings,
            EventHandler handler,
            EventPublisher publisher,
            Clock clock,
            LagListener lagListener) {
        this(settings, handler, publisher, clock, lagListener, null, PAUSE_AFTER_FAILURE);
    }

    /**
     * For the tests of the loop, which hand over a consumer that needs no broker and a short pause.
     *
     * @param consumers where the consumer comes from; {@code null} is a {@link KafkaConsumer} of the settings
     * @param pauseAfterFailure how long the loop waits before it tries again after a failure
     */
    RetryingConsumer(
            ConsumerSettings settings,
            EventHandler handler,
            EventPublisher publisher,
            Clock clock,
            LagListener lagListener,
            Supplier<Consumer<byte[], byte[]>> consumers,
            Duration pauseAfterFailure) {
        this.settings = settings;
        this.handler = handler;
        this.publisher = publisher;
        this.clock = clock;
        this.lagListener = lagListener;
        this.consumers = consumers != null ? consumers : () -> new KafkaConsumer<>(config());
        this.pauseAfterFailure = pauseAfterFailure;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        thread = new Thread(this::run, settings.clientId());
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public synchronized void stop() {
        running = false;
        Consumer<byte[], byte[]> consumer = active;
        if (consumer != null) {
            consumer.wakeup();
        }
        if (thread != null) {
            try {
                thread.join(10_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private Properties config() {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, settings.bootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, settings.groupId());
        props.put(ConsumerConfig.CLIENT_ID_CONFIG, settings.clientId());
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "20");
        return props;
    }

    private List<String> subscription() {
        List<String> all = new ArrayList<>();
        for (String topic : settings.topics()) {
            all.add(topic);
            all.add(topic + ".retry.1");
            all.add(topic + ".retry.2");
        }
        return all;
    }

    /** At most every 10 s: how far behind the consumer is on each topic it reads, for {@code kafka_consumer_lag}. */
    private void measureLag(Consumer<byte[], byte[]> consumer) {
        Instant now = clock.instant();
        if (lagMeasuredAt != null && Duration.between(lagMeasuredAt, now).compareTo(LAG_INTERVAL) < 0) {
            return;
        }
        try {
            Set<TopicPartition> assigned = consumer.assignment();
            if (assigned.isEmpty()) {
                return; // not assigned yet (the group is still being formed); try again at the next poll
            }
            lagMeasuredAt = now;
            Map<TopicPartition, Long> ends = consumer.endOffsets(assigned, LAG_TIMEOUT);
            Map<String, Long> behind = new TreeMap<>();
            for (TopicPartition partition : assigned) {
                long position = consumer.position(partition, LAG_TIMEOUT);
                long messages = Math.max(0, ends.getOrDefault(partition, position) - position);
                behind.merge(partition.topic(), messages, Long::sum);
            }
            behind.forEach((topic, count) -> lagListener.lag(settings.groupId(), topic, count));
        } catch (WakeupException e) {
            throw e;
        } catch (RuntimeException e) {
            LOG.debug("the lag of the consumer {} could not be measured", settings.clientId(), e);
        }
    }

    private void run() {
        try (Consumer<byte[], byte[]> consumer = consumers.get()) {
            active = consumer;
            consumer.subscribe(subscription());
            while (running) {
                try {
                    ConsumerRecords<byte[], byte[]> records = consumer.poll(Duration.ofSeconds(1));
                    for (ConsumerRecord<byte[], byte[]> record : records) {
                        process(record);
                        consumer.commitSync(Map.of(
                                new TopicPartition(record.topic(), record.partition()),
                                new OffsetAndMetadata(record.offset() + 1)));
                    }
                    measureLag(consumer);
                } catch (WakeupException e) {
                    LOG.debug("the consumer was woken up", e);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (RuntimeException e) {
                    LOG.warn(
                            "the consumer {} failed, it goes back to its last commit and tries again",
                            settings.clientId(),
                            e);
                    rewind(consumer);
                    pause();
                }
            }
        } catch (RuntimeException e) {
            LOG.error("the consumer {} stopped", settings.clientId(), e);
        } finally {
            active = null;
            running = false;
        }
    }

    private static void rewind(Consumer<byte[], byte[]> consumer) {
        for (TopicPartition partition : consumer.assignment()) {
            OffsetAndMetadata committed = consumer.committed(Set.of(partition)).get(partition);
            if (committed == null) {
                consumer.seekToBeginning(Set.of(partition));
            } else {
                consumer.seek(partition, committed.offset());
            }
        }
    }

    private void pause() {
        try {
            Thread.sleep(pauseAfterFailure.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    /** One record: handled, or handed on to a retry or the dead-letter topic. Throws only when even that did not work. */
    void process(ConsumerRecord<byte[], byte[]> record) throws InterruptedException {
        Map<String, String> headers = headers(record);
        if (isRetryOfAnotherGroup(record.topic(), headers)) {
            LOG.debug(
                    "a record of {} is a retry of the group {}, not of {}",
                    record.topic(),
                    headers.get(GROUP_HEADER),
                    settings.groupId());
            return;
        }
        waitUntilDue(headers);
        try {
            handler.handle(baseOf(record.topic()), record.value(), headers.get("event-id"));
        } catch (RetryableException e) {
            handOn(record, headers, e, true);
        } catch (PermanentException e) {
            handOn(record, headers, e, false);
        }
    }

    private static Map<String, String> headers(ConsumerRecord<byte[], byte[]> record) {
        Map<String, String> headers = new LinkedHashMap<>();
        for (Header header : record.headers()) {
            if (header.value() != null) {
                headers.put(header.key(), new String(header.value(), StandardCharsets.UTF_8));
            }
        }
        return headers;
    }

    /** A retry belongs to the group that failed; the other groups that read the same topics skip it. A base topic record is always for everyone. */
    private boolean isRetryOfAnotherGroup(String topic, Map<String, String> headers) {
        if (levelOf(topic) == 0) {
            return false;
        }
        String group = headers.get(GROUP_HEADER);
        return group != null && !group.equals(settings.groupId());
    }

    private void waitUntilDue(Map<String, String> headers) throws InterruptedException {
        String after = headers.get("retry-after");
        if (after == null) {
            return;
        }
        long due;
        try {
            due = Long.parseLong(after);
        } catch (NumberFormatException e) {
            LOG.warn("a retry-after header is not a number and is ignored: {}", after, e);
            return;
        }
        long wait = due - clock.millis();
        while (running && wait > 0) {
            Thread.sleep(Math.min(wait, 1000));
            wait = due - clock.millis();
        }
    }

    private void handOn(
            ConsumerRecord<byte[], byte[]> record,
            Map<String, String> headers,
            RuntimeException failure,
            boolean retryable) {
        int level = levelOf(record.topic());
        String base = baseOf(record.topic());
        String target;
        if (!retryable || level >= LAST_RETRY) {
            target = base + ".dlq";
        } else {
            target = base + ".retry." + (level + 1);
            Duration delay = level == 0 ? settings.firstRetryDelay() : settings.secondRetryDelay();
            headers.put("retry-after", Long.toString(clock.millis() + delay.toMillis()));
        }
        headers.put("source-topic", record.topic());
        headers.put("error", describe(failure));
        headers.put(GROUP_HEADER, settings.groupId());
        String key = record.key() == null ? null : new String(record.key(), StandardCharsets.UTF_8);
        try {
            publisher
                    .send(target, key, record.value(), headers)
                    .get(settings.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while handing an event on to " + target, e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("could not hand an event on to " + target, e);
        }
        if (target.endsWith(".dlq")) {
            LOG.error("an event of {} went to {}: {}", record.topic(), target, describe(failure), failure);
        } else {
            LOG.warn("an event of {} goes to {}: {}", record.topic(), target, describe(failure), failure);
        }
    }

    static int levelOf(String topic) {
        if (topic.endsWith(".retry.1")) {
            return 1;
        }
        return topic.endsWith(".retry.2") ? 2 : 0;
    }

    /** The topic an event was first published to: the name without {@code .retry.1} or {@code .retry.2}. */
    static String baseOf(String topic) {
        return levelOf(topic) == 0 ? topic : topic.substring(0, topic.length() - ".retry.1".length());
    }

    /** The error for a header and the log: the class and the message of the failure and of its cause, never more than a line. */
    private static String describe(RuntimeException failure) {
        Throwable cause = failure.getCause();
        String text = failure.getMessage()
                + (cause == null ? "" : " (" + cause.getClass().getSimpleName() + ")");
        return text.length() > 200 ? text.substring(0, 200) : text;
    }
}
