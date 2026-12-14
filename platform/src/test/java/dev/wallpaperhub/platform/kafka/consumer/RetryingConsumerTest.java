package dev.wallpaperhub.platform.kafka.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.wallpaperhub.platform.kafka.EventPublisher;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.KafkaException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Where an event goes: handled, a retry topic, or the dead-letter topic. No broker: the publisher is a recording one. */
class RetryingConsumerTest {

    private static final String TOPIC = "account.user.deleted.v1";
    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private static final byte[] VALUE = {0, 0, 0, 0, 7, 1, 2, 3};

    /** One record that was handed to the producer. */
    @SuppressWarnings("ArrayRecordComponent") // a test double: the bytes are only read
    record Sent(String topic, String key, byte[] value, Map<String, String> headers) {}

    /** A broker for the tests: it keeps what it was handed on, and can refuse. */
    static final class RecordingPublisher implements EventPublisher {

        final List<Sent> sent = new ArrayList<>();
        boolean refuses;

        @Override
        public Future<?> send(String topic, String key, byte[] value, Map<String, String> headers) {
            if (refuses) {
                return CompletableFuture.failedFuture(new KafkaException("not enough replicas"));
            }
            sent.add(new Sent(topic, key, value, Map.copyOf(headers)));
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void probe(String topic) {
            // not used by the tests
        }

        @Override
        public void close() {
            // nothing to close
        }
    }

    private EventHandler handler;
    private RecordingPublisher publisher;
    private RetryingConsumer consumer;

    @BeforeEach
    void setUp() {
        handler = mock(EventHandler.class);
        publisher = new RecordingPublisher();
        consumer = consumerOf("media", handler);
    }

    /** A consumer of a group, handing on to the shared recording publisher. */
    private RetryingConsumer consumerOf(String group, EventHandler groupHandler) {
        ConsumerSettings settings = new ConsumerSettings(
                "kafka:29092",
                group,
                group + "-user-deleted",
                List.of(TOPIC),
                Duration.ofSeconds(5),
                Duration.ofSeconds(30),
                Duration.ofSeconds(1));
        LagListener ignored = (consumerGroup, topic, messages) -> {};
        return new RetryingConsumer(settings, groupHandler, publisher, Clock.fixed(NOW, ZoneOffset.UTC), ignored);
    }

    private static ConsumerRecord<byte[], byte[]> record(String topic, String retryAfter) {
        ConsumerRecord<byte[], byte[]> record =
                new ConsumerRecord<>(topic, 0, 5L, "user-key".getBytes(StandardCharsets.UTF_8), VALUE);
        record.headers().add("event-id", "evt-1".getBytes(StandardCharsets.UTF_8));
        if (retryAfter != null) {
            record.headers().add("retry-after", retryAfter.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    private static ConsumerRecord<byte[], byte[]> recordOfGroup(String topic, String group) {
        ConsumerRecord<byte[], byte[]> record = record(topic, null);
        record.headers().add("consumer-group", group.getBytes(StandardCharsets.UTF_8));
        return record;
    }

    /** What a consumer of the retry topic gets when the broker delivers a record that was handed on. */
    private static ConsumerRecord<byte[], byte[]> delivered(Sent sent) {
        ConsumerRecord<byte[], byte[]> record =
                new ConsumerRecord<>(sent.topic(), 0, 0L, sent.key().getBytes(StandardCharsets.UTF_8), sent.value());
        sent.headers().forEach((name, value) -> record.headers().add(name, value.getBytes(StandardCharsets.UTF_8)));
        return record;
    }

    private void handlerFailsWith(RuntimeException failure) {
        doThrow(failure).when(handler).handle(any(), any(), any());
    }

    @Test
    void aHandledEventGoesNowhere() throws InterruptedException {
        consumer.process(record(TOPIC, null));

        verify(handler).handle(TOPIC, VALUE, "evt-1");
        assertThat(publisher.sent).isEmpty();
    }

    @Test
    void theHandlerGetsTheOriginalTopicAlsoForARetryRecord() throws InterruptedException {
        consumer.process(record(TOPIC + ".retry.2", null));

        verify(handler).handle(TOPIC, VALUE, "evt-1");
    }

    @Test
    void aRetryableFailureGoesToTheFirstRetryTopicWithItsDelayAndItsHeaders() throws InterruptedException {
        handlerFailsWith(new RetryableException("storage is down", new IllegalStateException("x")));

        consumer.process(record(TOPIC, null));

        assertThat(publisher.sent).hasSize(1);
        Sent sent = publisher.sent.get(0);
        assertThat(sent.topic()).isEqualTo(TOPIC + ".retry.1");
        assertThat(sent.key()).isEqualTo("user-key");
        assertThat(sent.value()).isEqualTo(VALUE);
        assertThat(sent.headers())
                .containsEntry("event-id", "evt-1")
                .containsEntry("retry-after", Long.toString(NOW.plusSeconds(5).toEpochMilli()))
                .containsEntry("source-topic", TOPIC)
                .containsEntry("consumer-group", "media")
                .containsKey("error");
    }

    @Test
    void aFailureOfTheFirstRetryGoesToTheSecondWithALongerDelay() throws InterruptedException {
        handlerFailsWith(new RetryableException("storage is down", new IllegalStateException("x")));

        consumer.process(record(TOPIC + ".retry.1", Long.toString(NOW.toEpochMilli() - 1)));

        assertThat(publisher.sent).hasSize(1);
        assertThat(publisher.sent.get(0).topic()).isEqualTo(TOPIC + ".retry.2");
        assertThat(publisher.sent.get(0).headers())
                .containsEntry("retry-after", Long.toString(NOW.plusSeconds(30).toEpochMilli()));
    }

    @Test
    void aFailureOfTheSecondRetryGoesToTheDeadLetterTopic() throws InterruptedException {
        handlerFailsWith(new RetryableException("storage is down", new IllegalStateException("x")));

        consumer.process(record(TOPIC + ".retry.2", null));

        assertThat(publisher.sent).hasSize(1);
        assertThat(publisher.sent.get(0).topic()).isEqualTo(TOPIC + ".dlq");
        assertThat(publisher.sent.get(0).headers()).doesNotContainKey("retry-after");
    }

    @Test
    void aPermanentFailureGoesStraightToTheDeadLetterTopic() throws InterruptedException {
        handlerFailsWith(new PermanentException("not an event", new IllegalArgumentException("x")));

        consumer.process(record(TOPIC, null));

        assertThat(publisher.sent).hasSize(1);
        assertThat(publisher.sent.get(0).topic()).isEqualTo(TOPIC + ".dlq");
        assertThat(publisher.sent.get(0).headers())
                .containsEntry("source-topic", TOPIC)
                .containsEntry("consumer-group", "media");
    }

    @Test
    void aRetryOfAnotherGroupIsLeftAlone() throws InterruptedException {
        consumer.process(recordOfGroup(TOPIC + ".retry.1", "account"));

        verifyNoInteractions(handler);
        assertThat(publisher.sent).isEmpty();
    }

    @Test
    void aRetryOfTheSameGroupIsHandled() throws InterruptedException {
        consumer.process(recordOfGroup(TOPIC + ".retry.2", "media"));

        verify(handler).handle(TOPIC, VALUE, "evt-1");
    }

    @Test
    void aRetryWithoutAGroupIsHandledByEveryGroup() throws InterruptedException {
        consumer.process(record(TOPIC + ".retry.1", null));

        verify(handler).handle(TOPIC, VALUE, "evt-1");
    }

    @Test
    void aRecordOfTheBaseTopicIsHandledWhateverItsHeaderSays() throws InterruptedException {
        consumer.process(recordOfGroup(TOPIC, "account"));

        verify(handler).handle(TOPIC, VALUE, "evt-1");
    }

    @Test
    void theGroupThatFailedStaysTheSameFromOneRetryToTheNext() throws InterruptedException {
        handlerFailsWith(new RetryableException("storage is down", new IllegalStateException("x")));

        consumer.process(recordOfGroup(TOPIC + ".retry.1", "media"));

        assertThat(publisher.sent).hasSize(1);
        assertThat(publisher.sent.get(0).topic()).isEqualTo(TOPIC + ".retry.2");
        assertThat(publisher.sent.get(0).headers()).containsEntry("consumer-group", "media");
    }

    @Test
    void aFailureOfOneGroupIsRetriedByThatGroupOnlyAndEndsInOneDeadLetterRecord() throws InterruptedException {
        EventHandler accountHandler = mock(EventHandler.class);
        RetryingConsumer account = consumerOf("account", accountHandler);
        handlerFailsWith(new RetryableException("storage is down", new IllegalStateException("x")));

        consumer.process(record(TOPIC, null)); // media fails: retry.1
        Sent firstRetry = publisher.sent.get(0);
        account.process(delivered(firstRetry)); // account reads the same retry topic and leaves it alone
        consumer.process(delivered(firstRetry)); // media fails again: retry.2
        Sent secondRetry = publisher.sent.get(1);
        account.process(delivered(secondRetry));
        consumer.process(delivered(secondRetry)); // media fails for the last time: dead letter

        verifyNoInteractions(accountHandler);
        assertThat(publisher.sent)
                .extracting(Sent::topic)
                .containsExactly(TOPIC + ".retry.1", TOPIC + ".retry.2", TOPIC + ".dlq");
    }

    @Test
    void whenEvenTheHandOverFailsTheRecordIsNotConsumed() {
        handlerFailsWith(new PermanentException("not an event", new IllegalArgumentException("x")));
        publisher.refuses = true;
        ConsumerRecord<byte[], byte[]> noEventId = new ConsumerRecord<>(TOPIC, 0, 1L, null, VALUE);

        assertThatThrownBy(() -> consumer.process(noEventId)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theLevelAndTheBaseOfATopicFollowItsSuffix() {
        assertThat(RetryingConsumer.levelOf(TOPIC)).isZero();
        assertThat(RetryingConsumer.levelOf(TOPIC + ".retry.1")).isEqualTo(1);
        assertThat(RetryingConsumer.levelOf(TOPIC + ".retry.2")).isEqualTo(2);
        assertThat(RetryingConsumer.baseOf(TOPIC)).isEqualTo(TOPIC);
        assertThat(RetryingConsumer.baseOf(TOPIC + ".retry.1")).isEqualTo(TOPIC);
        assertThat(RetryingConsumer.baseOf(TOPIC + ".retry.2")).isEqualTo(TOPIC);
    }
}
