package dev.wallpaperhub.account.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.account.user.PostgresSupport;
import dev.wallpaperhub.platform.kafka.KafkaEventPublisher;
import dev.wallpaperhub.platform.kafka.SchemaLookup;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import javax.sql.DataSource;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.DecoderFactory;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * The relay with the real producer on a real broker (the image of the template's docker-compose.yml) and a real PostgreSQL: the
 * events arrive as Avro in the wire format, with key and headers; and the situation of the chaos scenario {@code kafka-paused}: a
 * broker that is paused while the service keeps writing, and that comes back. Schema Registry is not part of this test: the schema
 * id comes from a fixed lookup, and the real registry is exercised by {@code make conformance} and the chaos scenario.
 */
@EnabledIf("dev.wallpaperhub.account.user.PostgresSupport#dockerAvailable")
class OutboxRelayKafkaTest {

    // the version of the template's docker-compose.yml
    private static final String IMAGE = "confluentinc/cp-kafka:8.4.1";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant AT = Instant.parse("2026-01-02T03:04:05.678Z");
    private static final int SCHEMA_ID = 11;
    private static final String TOPIC = UserEvents.PROFILE_UPDATED_TOPIC;
    private static final int PARTITIONS = 3;

    private static ConfluentKafkaContainer kafka;

    private JdbcClient jdbc;
    private TransactionTemplate transaction;
    private KafkaEventPublisher publisher;
    private OutboxRelay relay;

    @BeforeAll
    static void startKafka() throws Exception {
        if (!PostgresSupport.dockerAvailable()) {
            return;
        }
        Properties props = new Properties();
        for (int attempt = 1; ; attempt++) {
            kafka = new ConfluentKafkaContainer(IMAGE);
            kafka.start();
            props.put("bootstrap.servers", kafka.getBootstrapServers());
            // a host port that does not answer has to fail in seconds and not write 40 MB of reconnects in a minute
            Properties adminProps = new Properties();
            adminProps.putAll(props);
            adminProps.put("default.api.timeout.ms", "20000");
            adminProps.put("request.timeout.ms", "10000");
            adminProps.put("reconnect.backoff.ms", "500");
            adminProps.put("reconnect.backoff.max.ms", "2000");
            try (Admin admin = Admin.create(adminProps)) {
                admin.createTopics(List.of(new NewTopic(TOPIC, PARTITIONS, (short) 1)))
                        .all()
                        .get();
                break;
            } catch (ExecutionException e) {
                kafka.stop();
                if (attempt == 3) {
                    throw e;
                }
            }
        }
        awaitWritable(props);
    }

    /**
     * A topic that was created a moment ago can answer NOT_LEADER_OR_FOLLOWER for a few seconds (seen with this image), and the tests
     * use a delivery timeout of 4 s on purpose (a paused broker has to fail a batch quickly). So the fixture, not the tests, waits
     * until every partition has taken an acknowledged write. The record is empty and has no {@code event-id} header: {@link #consume}
     * skips it.
     */
    private static void awaitWritable(Properties connection) throws InterruptedException {
        Properties props = new Properties();
        props.putAll(connection);
        props.put("key.serializer", ByteArraySerializer.class.getName());
        props.put("value.serializer", ByteArraySerializer.class.getName());
        props.put("acks", "all");
        props.put("delivery.timeout.ms", "5000");
        props.put("request.timeout.ms", "2500");
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        try (KafkaProducer<byte[], byte[]> producer = new KafkaProducer<>(props)) {
            for (int partition = 0; partition < PARTITIONS; partition++) {
                while (true) {
                    try {
                        producer.send(new ProducerRecord<byte[], byte[]>(TOPIC, partition, null, new byte[0]))
                                .get();
                        break;
                    } catch (ExecutionException | KafkaException e) {
                        if (System.nanoTime() > deadline) {
                            throw new IllegalStateException(TOPIC + "-" + partition + " does not take writes", e);
                        }
                        Thread.sleep(250);
                    }
                }
            }
        }
    }

    @AfterAll
    static void stopKafka() {
        if (kafka != null) {
            kafka.stop();
        }
    }

    @BeforeEach
    void setUp() {
        DataSource dataSource = PostgresSupport.dataSource();
        jdbc = JdbcClient.create(dataSource);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        jdbc.sql("delete from outbox_event").update();
        // a short delivery timeout, so that a paused broker fails a batch in seconds
        publisher = new KafkaEventPublisher(
                kafka.getBootstrapServers(), "account-outbox-relay-test", Duration.ofSeconds(4));
        // the producer is created on first use: connect it now, so that the first batch of a test does not pay for the
        // connection
        publisher.probe(TOPIC);
        relay = new OutboxRelay(
                jdbc,
                transaction,
                t -> new SchemaLookup.Registered(SCHEMA_ID, ContractSchemas.schema(t)),
                publisher,
                JSON,
                100,
                Duration.ofSeconds(8));
    }

    @AfterEach
    void closePublisher() {
        publisher.close();
    }

    private UUID add(UUID user, String displayName) {
        OutboxMessage message = UserEvents.profileUpdated(UUID.randomUUID(), user, "user", displayName, null, AT);
        transaction.executeWithoutResult(status -> new OutboxWriter(jdbc, JSON).add(message));
        return message.eventId();
    }

    private long unpublished() {
        return jdbc.sql("select count(*) from outbox_event where published_at is null")
                .query(Long.class)
                .single();
    }

    /**
     * The records of the given events, read from the start of the topic until each of them was seen (duplicates are allowed:
     * at-least-once). The topic is shared by the tests of this class and is never emptied, so the records of other events, and the empty
     * warm-up records of {@code awaitWritable}, are skipped.
     */
    private List<ConsumerRecord<byte[], byte[]>> consume(UUID... events) {
        Set<String> expected = new TreeSet<>();
        for (UUID event : events) {
            expected.add(event.toString());
        }
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "outbox-relay-test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        List<ConsumerRecord<byte[], byte[]>> records = new ArrayList<>();
        Set<String> seen = new TreeSet<>();
        try (KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(List.of(TOPIC));
            long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
            while (!seen.containsAll(expected) && System.nanoTime() < deadline) {
                for (ConsumerRecord<byte[], byte[]> record : consumer.poll(Duration.ofMillis(500))) {
                    String eventId = header(record, "event-id");
                    if (eventId != null && expected.contains(eventId)) {
                        records.add(record);
                        seen.add(eventId);
                    }
                }
            }
        }
        return records;
    }

    private static String header(ConsumerRecord<byte[], byte[]> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    private static GenericRecord decode(byte[] value) throws IOException {
        assertThat(value[0]).isZero();
        assertThat(ByteBuffer.wrap(value, 1, 4).getInt()).isEqualTo(SCHEMA_ID);
        return new GenericDatumReader<GenericRecord>(ContractSchemas.schema(TOPIC))
                .read(null, DecoderFactory.get().binaryDecoder(value, 5, value.length - 5, null));
    }

    @Test
    void eventsArriveAsAvroWithTheKeyAndTheHeaders() throws IOException {
        UUID user = UUID.randomUUID();
        UUID first = add(user, "Alice");
        UUID second = add(user, "Alice B.");

        OutboxRelay.BatchResult result = relay.publishBatch();

        assertThat(result.published()).isEqualTo(2);
        assertThat(unpublished()).isZero();
        List<ConsumerRecord<byte[], byte[]>> records = consume(first, second);
        assertThat(records).hasSize(2);
        // one user is one key, so one partition, so the order of the rows of outbox_event (by id)
        assertThat(records).extracting(r -> header(r, "event-id")).containsExactly(first.toString(), second.toString());
        assertThat(records)
                .extracting(r -> new String(r.key(), StandardCharsets.UTF_8))
                .containsOnly(user.toString());
        GenericRecord record = decode(records.get(1).value());
        assertThat(record.get("displayName")).hasToString("Alice B.");
        assertThat(record.get("occurredAt")).isEqualTo(AT.toEpochMilli());
    }

    @Test
    void aPausedBrokerLosesNothingAndTheBacklogDrainsWhenItIsBack() throws Exception {
        UUID before = add(UUID.randomUUID(), "before");
        assertThat(relay.publishBatch().published()).isEqualTo(1); // the relay can publish before the pause

        var docker = kafka.getDockerClient();
        docker.pauseContainerCmd(kafka.getContainerId()).exec();
        UUID during1 = add(UUID.randomUUID(), "during 1"); // the writes of the service do not notice the broker
        UUID during2 = add(UUID.randomUUID(), "during 2");
        try {
            OutboxRelay.BatchResult failed = relay.publishBatch();

            assertThat(failed.published()).isZero();
            assertThat(failed.failed()).isPositive();
            assertThat(unpublished()).isEqualTo(2); // the backlog: outbox_pending
        } finally {
            docker.unpauseContainerCmd(kafka.getContainerId()).exec();
        }

        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        while (unpublished() > 0 && System.nanoTime() < deadline) {
            relay.publishBatch();
            Thread.sleep(500);
        }
        assertThat(unpublished()).isZero();

        // at least once: every event is there, and any of them may be there twice
        Map<String, Integer> count = new HashMap<>();
        consume(before, during1, during2).forEach(r -> count.merge(header(r, "event-id"), 1, Integer::sum));
        assertThat(count.keySet()).containsExactlyInAnyOrder(before.toString(), during1.toString(), during2.toString());
    }
}
