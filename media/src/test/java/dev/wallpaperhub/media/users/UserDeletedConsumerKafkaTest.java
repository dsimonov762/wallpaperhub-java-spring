package dev.wallpaperhub.media.users;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import dev.wallpaperhub.media.asset.PostgresSupport;
import dev.wallpaperhub.media.metrics.RecordedMetrics;
import dev.wallpaperhub.platform.kafka.KafkaEventPublisher;
import dev.wallpaperhub.platform.kafka.consumer.ConsumerSettings;
import dev.wallpaperhub.platform.kafka.consumer.EventHandler;
import dev.wallpaperhub.platform.kafka.consumer.LagListener;
import dev.wallpaperhub.platform.kafka.consumer.PermanentException;
import dev.wallpaperhub.platform.kafka.consumer.RetryableException;
import dev.wallpaperhub.platform.kafka.consumer.RetryingConsumer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.testcontainers.kafka.ConfluentKafkaContainer;

/**
 * The consumer on a real broker (the image of the template's docker-compose.yml), with the topics of kafka-init (the topic,
 * {@code .retry.1}, {@code .retry.2}, {@code .dlq}) and the handler replaced: an event that fails once is tried again from
 * {@code .retry.1} and then handled, and an event that is wrong goes to {@code .dlq} with its error. Schema Registry is not part
 * of the test (the handler is replaced), so the schema code has its own tests.
 */
@EnabledIf("dev.wallpaperhub.media.asset.PostgresSupport#dockerAvailable")
class UserDeletedConsumerKafkaTest {

    private static final String IMAGE = "confluentinc/cp-kafka:8.4.1";
    private static final String TOPIC = UsersConfiguration.USER_DELETED;
    private static final List<String> TOPICS = List.of(TOPIC, TOPIC + ".retry.1", TOPIC + ".retry.2", TOPIC + ".dlq");

    private static ConfluentKafkaContainer kafka;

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
                admin.createTopics(TOPICS.stream()
                                .map(name -> new NewTopic(name, 1, (short) 1))
                                .toList())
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

    @AfterAll
    static void stopKafka() {
        if (kafka != null) {
            kafka.stop();
        }
    }

    /** A topic that was created a moment ago can answer NOT_LEADER_OR_FOLLOWER for a few seconds: the fixture waits, not the test. */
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
            for (String topic : TOPICS) {
                while (true) {
                    try {
                        producer.send(new ProducerRecord<byte[], byte[]>(topic, 0, null, new byte[0]))
                                .get();
                        break;
                    } catch (ExecutionException | KafkaException e) {
                        if (System.nanoTime() > deadline) {
                            throw new IllegalStateException(topic + " does not take writes", e);
                        }
                        Thread.sleep(250);
                    }
                }
            }
        }
    }

    @Test
    void anEventThatFailsOnceIsRetriedAndAWrongEventEndsInTheDeadLetterTopic() throws Exception {
        EventHandler handler = mock(EventHandler.class);
        doThrow(new RetryableException("storage is down", new IllegalStateException("x")))
                .doNothing()
                .when(handler)
                .handle(any(), any(), eq("evt-retry"));
        doThrow(new PermanentException("not an event", new IllegalArgumentException("x")))
                .when(handler)
                .handle(any(), any(), eq("evt-wrong"));
        ConsumerSettings settings = new ConsumerSettings(
                kafka.getBootstrapServers(),
                "media-test",
                "media-test",
                List.of(TOPIC),
                Duration.ofSeconds(1),
                Duration.ofSeconds(1),
                Duration.ofSeconds(10));
        RecordedMetrics recorded = new RecordedMetrics();
        byte[] retryValue = {0, 0, 0, 0, 1, 11};
        byte[] wrongValue = {0, 0, 0, 0, 1, 22};

        try (KafkaEventPublisher publisher =
                new KafkaEventPublisher(kafka.getBootstrapServers(), "media-test", Duration.ofSeconds(10))) {
            LagListener lag = recorded.metrics()::consumerLag;
            RetryingConsumer consumer = new RetryingConsumer(settings, handler, publisher, Clock.systemUTC(), lag);
            consumer.start();
            try {
                publisher
                        .send(TOPIC, "user-1", retryValue, Map.of("event-id", "evt-retry"))
                        .get();
                publisher
                        .send(TOPIC, "user-2", wrongValue, Map.of("event-id", "evt-wrong"))
                        .get();

                verify(handler, timeout(40_000).times(2)).handle(eq(TOPIC), any(), eq("evt-retry"));
                verify(handler, timeout(40_000).times(1)).handle(eq(TOPIC), any(), eq("evt-wrong"));
                ConsumerRecord<byte[], byte[]> dead = readOne(TOPIC + ".dlq", "evt-wrong");
                assertThat(dead.value()).isEqualTo(wrongValue);
                assertThat(new String(dead.headers().lastHeader("source-topic").value(), StandardCharsets.UTF_8))
                        .isEqualTo(TOPIC);
                assertThat(dead.headers().lastHeader("error")).isNotNull();
                verify(handler, times(2)).handle(any(), any(), eq("evt-retry")); // and not a third time
                awaitLagOfAllTopics(recorded);
                assertThat(recorded.longValues("kafka.consumer.lag").keySet())
                        .hasSize(3)
                        .allMatch(key -> key.startsWith("group=media-test,topic=" + TOPIC));
            } finally {
                consumer.stop();
            }
        }
    }

    /** The consumer measures its lag when it has its partitions (and then every 10 s): the three topics show up within moments. */
    private static void awaitLagOfAllTopics(RecordedMetrics recorded) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (recorded.longValues("kafka.consumer.lag").size() < 3 && System.nanoTime() < deadline) {
            Thread.sleep(250);
        }
    }

    /** The first non-empty record of the topic that carries the event id (the fixture's empty records are skipped). */
    private static ConsumerRecord<byte[], byte[]> readOne(String topic, String eventId) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "test-reader-" + topic);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        try (KafkaConsumer<byte[], byte[]> reader = new KafkaConsumer<>(props)) {
            reader.subscribe(List.of(topic));
            while (System.nanoTime() < deadline) {
                ConsumerRecords<byte[], byte[]> records = reader.poll(Duration.ofSeconds(1));
                for (ConsumerRecord<byte[], byte[]> record : records) {
                    Header header = record.headers().lastHeader("event-id");
                    if (header != null && eventId.equals(new String(header.value(), StandardCharsets.UTF_8))) {
                        return record;
                    }
                }
            }
        }
        throw new AssertionError("no record with event-id " + eventId + " on " + topic);
    }
}
