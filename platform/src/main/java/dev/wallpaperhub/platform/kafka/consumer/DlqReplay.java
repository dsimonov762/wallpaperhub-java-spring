package dev.wallpaperhub.platform.kafka.consumer;

import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.KafkaEventPublisher;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Puts the dead letters of a topic back into the game: reads {@code <topic>.dlq} and hands the chosen records to
 * {@code <topic>.retry.1}, where the consumer group that failed with them reads them again (README 5.6). It is a tool for an
 * operator, after the cause is fixed (the registry was down for an hour, a bug was deployed and rolled back), not part of a service.
 *
 * <p>What it does and does not do:
 * <ul>
 *   <li>A record keeps its key, its value and its headers, among them {@code consumer-group}: only the group that failed
 *       retries it, the other groups that read the same retry topic leave it alone. {@code retry-after} is removed (it would
 *       make the consumer wait for a time that has long passed), {@code replayed-from} and {@code replayed-at} are added.
 *   <li>The dead-letter topic is not changed: Kafka does not delete single records. Replaying a record twice is harmless
 *       for the consumers (they dedupe on {@code event-id}), but a record that fails again lands in the dead-letter topic
 *       again, as a new record. {@code --event-id}, {@code --since} and {@code --limit} narrow what is replayed.
 *   <li>Without {@code --replay} nothing is sent: the records are only listed (partition, offset, time, event id, group, error).
 * </ul>
 *
 * <p>Run it inside the container of the service whose group failed (it needs the broker the service uses), see
 * {@code docs/CHEATSHEET.md}: {@code make dlq-replay SVC=notification ARGS="--topic account.user.registered.v1"}.
 */
public final class DlqReplay {

    private static final Logger LOG = LoggerFactory.getLogger(DlqReplay.class);

    static final String REPLAYED_FROM = "replayed-from";
    static final String REPLAYED_AT = "replayed-at";

    private static final Duration POLL = Duration.ofSeconds(1);
    private static final Duration LOOKUP_TIMEOUT = Duration.ofSeconds(10);
    private static final int EMPTY_POLLS_BEFORE_GIVING_UP = 30;

    /**
     * What to replay.
     *
     * @param topic the topic the events were first published to ({@code account.user.registered.v1}); its {@code .dlq} is read
     * @param group only records that the consumer group failed with, or null for every group
     * @param eventId only the record with this {@code event-id} header, or null
     * @param since only records written to the dead-letter topic at or after this time, or null
     * @param limit the most records to take (the oldest first)
     * @param replay false: only list the records
     */
    public record Options(String topic, String group, String eventId, Instant since, int limit, boolean replay) {}

    /**
     * What happened.
     *
     * @param inTopic how many records the dead-letter topic had when it was read
     * @param selected how many of them matched the options
     * @param replayed how many were handed to the retry topic (0 when only listing)
     */
    public record Result(int inTopic, int selected, int replayed) {}

    /** Where the dead letters come from. */
    public interface Source {

        /** Every record that the topic has now, oldest first within a partition. */
        List<ConsumerRecord<byte[], byte[]>> readAll(String topic);
    }

    private final Source source;
    private final EventPublisher publisher;
    private final Clock clock;
    private final Duration sendTimeout;
    private final PrintStream out;

    public DlqReplay(Source source, EventPublisher publisher, Clock clock, Duration sendTimeout, PrintStream out) {
        this.source = source;
        this.publisher = publisher;
        this.clock = clock;
        this.sendTimeout = sendTimeout;
        this.out = out;
    }

    /** Reads the dead-letter topic, lists the chosen records and, with {@code replay}, hands them to the first retry topic. */
    public Result run(Options options) {
        String dlq = options.topic() + ".dlq";
        List<ConsumerRecord<byte[], byte[]>> all = new ArrayList<>(source.readAll(dlq));
        all.sort(Comparator.comparingLong(record -> record.timestamp())); // oldest first across the partitions
        List<ConsumerRecord<byte[], byte[]>> chosen = new ArrayList<>();
        for (ConsumerRecord<byte[], byte[]> record : all) {
            if (chosen.size() < options.limit() && matches(record, options)) {
                chosen.add(record);
            }
        }
        out.println(all.size() + " record(s) in " + dlq + ", " + chosen.size() + " selected");
        for (ConsumerRecord<byte[], byte[]> record : chosen) {
            out.println(describe(record));
        }
        if (!options.replay()) {
            out.println("nothing was sent (add --replay to hand them to " + options.topic() + ".retry.1)");
            return new Result(all.size(), chosen.size(), 0);
        }
        int replayed = 0;
        for (ConsumerRecord<byte[], byte[]> record : chosen) {
            try {
                replay(record, options.topic() + ".retry.1");
            } catch (RuntimeException e) {
                out.println("stopped after " + replayed + " of " + chosen.size() + " record(s): " + e.getMessage());
                throw e;
            }
            replayed++;
        }
        out.println(replayed + " record(s) handed to " + options.topic() + ".retry.1");
        return new Result(all.size(), chosen.size(), replayed);
    }

    /** The records of a topic read with a Kafka consumer that is assigned its partitions by hand: no group, nothing is committed. */
    public static final class ConsumerSource implements Source {

        private final Consumer<byte[], byte[]> consumer;

        public ConsumerSource(Consumer<byte[], byte[]> consumer) {
            this.consumer = consumer;
        }

        @Override
        public List<ConsumerRecord<byte[], byte[]>> readAll(String dlq) {
            List<PartitionInfo> infos = consumer.partitionsFor(dlq, LOOKUP_TIMEOUT);
            if (infos == null || infos.isEmpty()) {
                throw new IllegalArgumentException("the topic " + dlq + " does not exist");
            }
            List<TopicPartition> partitions = new ArrayList<>();
            for (PartitionInfo info : infos) {
                partitions.add(new TopicPartition(info.topic(), info.partition()));
            }
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            Map<TopicPartition, Long> ends = consumer.endOffsets(partitions, LOOKUP_TIMEOUT);
            List<ConsumerRecord<byte[], byte[]>> records = new ArrayList<>();
            int empty = 0;
            while (!allRead(partitions, ends)) {
                if (empty >= EMPTY_POLLS_BEFORE_GIVING_UP) {
                    // retention may have deleted records, or the broker does not answer: say that the list can be short
                    LOG.warn(
                            "gave up on {} after {} polls without a record: {} record(s) read, there may be more",
                            dlq,
                            empty,
                            records.size());
                    break;
                }
                ConsumerRecords<byte[], byte[]> polled = consumer.poll(POLL);
                empty = polled.isEmpty() ? empty + 1 : 0;
                for (ConsumerRecord<byte[], byte[]> record : polled) {
                    TopicPartition partition = new TopicPartition(record.topic(), record.partition());
                    if (record.offset() < ends.get(partition)) {
                        records.add(record);
                    }
                }
            }
            return records;
        }

        private boolean allRead(List<TopicPartition> partitions, Map<TopicPartition, Long> ends) {
            for (TopicPartition partition : partitions) {
                if (consumer.position(partition, LOOKUP_TIMEOUT) < ends.get(partition)) {
                    return false;
                }
            }
            return true;
        }
    }

    private static boolean matches(ConsumerRecord<byte[], byte[]> record, Options options) {
        Map<String, String> headers = headers(record);
        if (options.group() != null && !options.group().equals(headers.get(RetryingConsumer.GROUP_HEADER))) {
            return false;
        }
        if (options.eventId() != null && !options.eventId().equals(headers.get("event-id"))) {
            return false;
        }
        return options.since() == null || record.timestamp() >= options.since().toEpochMilli();
    }

    private void replay(ConsumerRecord<byte[], byte[]> record, String target) {
        Map<String, String> headers = headers(record);
        headers.remove("retry-after");
        headers.put(REPLAYED_FROM, record.topic() + "@" + record.partition() + ":" + record.offset());
        headers.put(REPLAYED_AT, Long.toString(clock.millis()));
        String key = record.key() == null ? null : new String(record.key(), StandardCharsets.UTF_8);
        try {
            publisher.send(target, key, record.value(), headers).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while handing a record to " + target, e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("could not hand a record to " + target, e);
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

    private static String describe(ConsumerRecord<byte[], byte[]> record) {
        Map<String, String> headers = headers(record);
        String position = record.partition() + ":" + record.offset();
        String time = Instant.ofEpochMilli(record.timestamp()).toString();
        String eventId = headers.getOrDefault("event-id", "-");
        String group = headers.getOrDefault(RetryingConsumer.GROUP_HEADER, "-");
        String from = headers.getOrDefault("source-topic", "-");
        String error = headers.getOrDefault("error", "-");
        return position + " " + time + " event-id=" + eventId + " group=" + group + " from=" + from + " error=" + error;
    }

    private static final String USAGE = """
            usage: DlqReplay --topic <topic> [--group <consumer group>] [--event-id <id>] [--since <ISO instant>]
                             [--limit <n, default 100>] [--replay]
                             [--bootstrap <host:port>, default: the variable KAFKA_BOOTSTRAP_SERVERS]
            Lists the records of <topic>.dlq; with --replay hands them to <topic>.retry.1.""";

    private static final Set<String> VALUE_OPTIONS =
            Set.of("topic", "group", "event-id", "since", "limit", "bootstrap");

    /** The command line: exit code 0 done, 1 failed, 2 wrong arguments. */
    public static void main(String[] args) {
        Options options;
        String bootstrap;
        try {
            Map<String, String> given = parse(args);
            bootstrap = given.getOrDefault("bootstrap", System.getenv("KAFKA_BOOTSTRAP_SERVERS"));
            String topic = given.get("topic");
            if (topic == null || bootstrap == null || bootstrap.isBlank()) {
                throw new IllegalArgumentException("--topic and a broker are required");
            }
            String since = given.get("since");
            int limit = Integer.parseInt(given.getOrDefault("limit", "100"));
            if (limit < 1) {
                throw new IllegalArgumentException("--limit must be at least 1");
            }
            options = new Options(
                    topic,
                    given.get("group"),
                    given.get("event-id"),
                    since == null ? null : Instant.parse(since),
                    limit,
                    given.containsKey("replay"));
        } catch (IllegalArgumentException | DateTimeParseException e) {
            System.err.println(e.getMessage());
            System.err.println(USAGE);
            System.exit(2);
            return;
        }
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        props.put(ConsumerConfig.CLIENT_ID_CONFIG, "dlq-replay");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        try (KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(props);
                KafkaEventPublisher publisher =
                        new KafkaEventPublisher(bootstrap, "dlq-replay", Duration.ofSeconds(20))) {
            Source source = new ConsumerSource(consumer);
            new DlqReplay(source, publisher, Clock.systemUTC(), Duration.ofSeconds(20), System.out).run(options);
        } catch (RuntimeException e) {
            System.err.println("failed: " + e.getMessage());
            System.exit(1);
        }
    }

    static Map<String, String> parse(String[] args) {
        Map<String, String> given = new HashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("--")) {
                throw new IllegalArgumentException("unexpected argument " + arg);
            }
            String name = arg.substring(2);
            if (name.equals("replay")) {
                given.put(name, "true");
            } else if (!VALUE_OPTIONS.contains(name)) {
                // a mistyped filter must not be ignored: with --replay it would send more than was asked for
                throw new IllegalArgumentException("unknown option " + arg);
            } else if (i + 1 < args.length) {
                given.put(name, args[++i]);
            } else {
                throw new IllegalArgumentException("--" + name + " needs a value");
            }
        }
        return given;
    }
}
