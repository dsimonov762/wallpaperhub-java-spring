package dev.wallpaperhub.media.users;

import dev.wallpaperhub.media.metrics.MediaMetrics;
import dev.wallpaperhub.media.pipeline.EventsProperties;
import dev.wallpaperhub.platform.kafka.EventPublisher;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
 * The consumer of {@code account.user.deleted.v1} with the retry topics and the dead-letter topic of README 5.6. One thread reads {@code <topic>}, {@code <topic>.retry.1}
 * and {@code <topic>.retry.2} in the group {@code media}; the offset of a record is committed only after the record has been handled <em>or</em> handed on:
 * <ul>
 *   <li>handled: the user's assets are removed (see {@link UserDeletedHandler});
 *   <li>a failure that another try may fix goes to the next retry topic with a {@code retry-after} header, and from {@code .retry.2} to the dead-letter topic;
 *   <li>a failure that no try can fix goes straight to {@code <topic>.dlq}, with the error in a header.
 * </ul>
 * A retry record that is not due yet makes the thread wait (the delays are seconds, far below {@code max.poll.interval.ms}). If even the hand-over fails (Kafka is
 * away), nothing is committed, the consumer goes back to its last committed offsets and tries again a few seconds later.
 */
class UserDeletedConsumer implements SmartLifecycle {

    static final String TOPIC = "account.user.deleted.v1";
    private static final Logger LOG = LoggerFactory.getLogger(UserDeletedConsumer.class);
    private static final int LAST_RETRY = 2;
    private static final Duration PAUSE_AFTER_FAILURE = Duration.ofSeconds(5);
    private static final Duration LAG_INTERVAL = Duration.ofSeconds(10);
    private static final Duration LAG_TIMEOUT = Duration.ofSeconds(5);

    private final ConsumerProperties properties;
    private final EventsProperties events;
    private final UserDeletedHandler handler;
    private final EventPublisher publisher;
    private final Clock clock;
    private final MediaMetrics metrics;

    private volatile boolean running;
    private volatile KafkaConsumer<byte[], byte[]> active;
    private Thread thread;
    private Instant lagMeasuredAt; // only the consumer thread reads and writes it

    UserDeletedConsumer(
            ConsumerProperties properties,
            EventsProperties events,
            UserDeletedHandler handler,
            EventPublisher publisher,
            Clock clock,
            MediaMetrics metrics) {
        this.properties = properties;
        this.events = events;
        this.handler = handler;
        this.publisher = publisher;
        this.clock = clock;
        this.metrics = metrics;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        thread = new Thread(this::run, "media-user-deleted");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public synchronized void stop() {
        running = false;
        KafkaConsumer<byte[], byte[]> consumer = active;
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
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, events.bootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, properties.groupId());
        props.put(ConsumerConfig.CLIENT_ID_CONFIG, "media-user-deleted");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "20");
        return props;
    }

    /** At most every 10 s: how far behind the consumer is on each topic it reads, for {@code kafka_consumer_lag}. */
    private void measureLag(KafkaConsumer<byte[], byte[]> consumer) {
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
            behind.forEach((topic, count) -> metrics.consumerLag(properties.groupId(), topic, count));
        } catch (WakeupException e) {
            throw e;
        } catch (RuntimeException e) {
            LOG.debug("the lag of the consumer of {} could not be measured", TOPIC, e);
        }
    }

    private void run() {
        try (KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(config())) {
            active = consumer;
            consumer.subscribe(List.of(TOPIC, TOPIC + ".retry.1", TOPIC + ".retry.2"));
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
                    LOG.warn("the consumer of {} failed, it goes back to its last commit and tries again", TOPIC, e);
                    rewind(consumer);
                    pause();
                }
            }
        } catch (RuntimeException e) {
            LOG.error("the consumer of {} stopped", TOPIC, e);
        } finally {
            active = null;
            running = false;
        }
    }

    private static void rewind(KafkaConsumer<byte[], byte[]> consumer) {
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
            Thread.sleep(PAUSE_AFTER_FAILURE.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    /** One record: handled, or handed on to a retry or the dead-letter topic. Throws only when even that did not work. */
    void process(ConsumerRecord<byte[], byte[]> record) throws InterruptedException {
        Map<String, String> headers = headers(record);
        waitUntilDue(headers);
        try {
            handler.handle(record.value(), headers.get("event-id"));
        } catch (UserDeletedHandler.Retryable e) {
            handOn(record, headers, e, true);
        } catch (UserDeletedHandler.Permanent e) {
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
        String base = TOPIC;
        String target;
        if (!retryable || level >= LAST_RETRY) {
            target = base + ".dlq";
        } else {
            target = base + ".retry." + (level + 1);
            Duration delay = level == 0 ? properties.firstRetryDelay() : properties.secondRetryDelay();
            headers.put("retry-after", Long.toString(clock.millis() + delay.toMillis()));
        }
        headers.put("source-topic", record.topic());
        headers.put("error", describe(failure));
        String key = record.key() == null ? null : new String(record.key(), StandardCharsets.UTF_8);
        try {
            publisher
                    .send(target, key, record.value(), headers)
                    .get(events.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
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

    /** The error for a header and the log: the class and the message of the failure and of its cause, never more than a line. */
    private static String describe(RuntimeException failure) {
        Throwable cause = failure.getCause();
        String text = failure.getMessage()
                + (cause == null ? "" : " (" + cause.getClass().getSimpleName() + ")");
        return text.length() > 200 ? text.substring(0, 200) : text;
    }
}
