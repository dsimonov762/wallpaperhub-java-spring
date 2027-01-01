package dev.wallpaperhub.platform.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.opentelemetry.api.trace.Span;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The record that reaches the producer, and when the producer is created and closed. */
class KafkaEventPublisherTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-00f067aa0ba902b7-01";

    private Producer<byte[], byte[]> producer;
    private AtomicInteger created;
    private List<ProducerRecord<byte[], byte[]>> sent;
    private List<String> traceIdsInSend;
    private CompletableFuture<RecordMetadata> acknowledged;
    private KafkaEventPublisher publisher;

    @SuppressWarnings("unchecked") // a mock of a generic interface
    @BeforeEach
    void setUp() {
        producer = mock(Producer.class);
        created = new AtomicInteger();
        sent = new ArrayList<>();
        traceIdsInSend = new ArrayList<>();
        acknowledged = CompletableFuture.completedFuture(null);
        when(producer.send(any())).thenAnswer(invocation -> {
            sent.add(invocation.getArgument(0));
            traceIdsInSend.add(Span.current().getSpanContext().getTraceId());
            return acknowledged;
        });
        publisher = new KafkaEventPublisher(() -> {
            created.incrementAndGet();
            return producer;
        });
    }

    private static String text(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    @Test
    void theProducerIsNotCreatedBeforeTheFirstUse() {
        assertThat(created).hasValue(0);
        publisher.close();

        assertThat(created).hasValue(0);
        verify(producer, never()).close(any(Duration.class));
    }

    @Test
    void theKeyTheValueAndTheHeadersArriveAsUtf8() {
        byte[] value = {1, 2, 3};
        Future<?> result = publisher.send("media.asset.processed.v1", "käy-1", value, Map.of("event-id", "e-ü"));

        assertThat(result).isSameAs(acknowledged);
        assertThat(sent).hasSize(1);
        ProducerRecord<byte[], byte[]> record = sent.get(0);
        assertThat(record.topic()).isEqualTo("media.asset.processed.v1");
        assertThat(text(record.key())).isEqualTo("käy-1");
        assertThat(record.value()).isEqualTo(value);
        assertThat(record.headers().lastHeader("event-id").value()).isEqualTo("e-ü".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void aNullKeyStaysNull() {
        var _ = publisher.send("t", null, new byte[] {1}, Map.of());

        assertThat(sent.get(0).key()).isNull();
        assertThat(sent.get(0).headers().toArray()).isEmpty();
    }

    @Test
    void theTraceOfTheHeaderIsTheCurrentOneWhileTheProducerSends() {
        var _ = publisher.send("t", "k", new byte[] {1}, Map.of("traceparent", TRACEPARENT));

        assertThat(traceIdsInSend).containsExactly(TRACE_ID);
        assertThat(Span.current().getSpanContext().isValid()).isFalse(); // the scope is closed again
    }

    @Test
    void withoutATraceHeaderThereIsNoCurrentTrace() {
        var _ = publisher.send("t", "k", new byte[] {1}, Map.of());

        assertThat(traceIdsInSend).containsExactly("00000000000000000000000000000000");
    }

    @Test
    void oneProducerServesEverySend() {
        var _ = publisher.send("t", "a", new byte[] {1}, Map.of());
        var _ = publisher.send("t", "b", new byte[] {2}, Map.of());

        assertThat(created).hasValue(1);
        assertThat(sent).hasSize(2);
    }

    @Test
    void aProbeAsksForThePartitionsOfTheTopic() {
        publisher.probe("media.asset.processed.v1");

        verify(producer).partitionsFor("media.asset.processed.v1");
    }

    @Test
    void aProbeThatTheBrokerDoesNotAnswerFails() {
        when(producer.partitionsFor("t")).thenThrow(new TimeoutException("no metadata"));

        assertThatThrownBy(() -> publisher.probe("t")).isInstanceOf(TimeoutException.class);
    }

    @Test
    void closeClosesTheProducerOnceAndASendAfterwardsMakesANewOne() {
        var _ = publisher.send("t", "k", new byte[] {1}, Map.of());

        publisher.close();
        publisher.close();

        verify(producer, times(1)).close(Duration.ofSeconds(5));
        var _ = publisher.send("t", "k", new byte[] {1}, Map.of());
        assertThat(created).hasValue(2);
    }

    @Test
    void theProducerIsIdempotentWaitsForAllReplicasAndHasBoundedTimeouts() {
        Duration delivery = Duration.ofSeconds(40);
        Duration request = Duration.ofSeconds(15);
        Properties props = KafkaEventPublisher.config("kafka:9092", "account-outbox-relay", delivery, request);

        assertThat(props)
                .containsEntry("bootstrap.servers", "kafka:9092")
                .containsEntry("client.id", "account-outbox-relay")
                .containsEntry("enable.idempotence", "true")
                .containsEntry("acks", "all")
                .containsEntry("delivery.timeout.ms", "40000")
                .containsEntry("request.timeout.ms", "15000")
                .containsEntry("max.block.ms", "15000");
    }

    @Test
    void theRealProducerIsBuiltFromThatConfigAndAProbeOfAMissingBrokerTimesOut() {
        // port 9 (discard) refuses connections; the request timeout is half of the delivery timeout, so this takes
        // about 200 ms. Only a TimeoutException will do: a config that the client rejects is a KafkaException as well
        KafkaEventPublisher real = new KafkaEventPublisher("localhost:9", "test", Duration.ofMillis(400));
        try {
            assertThatThrownBy(() -> real.probe("t")).isInstanceOf(TimeoutException.class);
        } finally {
            real.close();
        }
    }
}
