package dev.wallpaperhub.media.users;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import dev.wallpaperhub.media.metrics.MediaMetrics;
import dev.wallpaperhub.media.pipeline.EventsProperties;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Where an event goes: handled, a retry topic, or the dead-letter topic. No broker: the publisher is a recording one. */
class UserDeletedConsumerTest {

    private static final String TOPIC = UserDeletedConsumer.TOPIC;
    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private static final byte[] VALUE = {0, 0, 0, 0, 7, 1, 2, 3};

    private UserDeletedHandler handler;
    private RecordingPublisher publisher;
    private UserDeletedConsumer consumer;

    @BeforeEach
    void setUp() {
        handler = mock(UserDeletedHandler.class);
        publisher = new RecordingPublisher();
        ConsumerProperties properties = new ConsumerProperties(
                true, "media", Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofDays(7));
        EventsProperties events = new EventsProperties(
                true, "kafka:29092", "http://registry", Duration.ofSeconds(1), Duration.ofSeconds(60), 3);
        consumer = new UserDeletedConsumer(
                properties, events, handler, publisher, Clock.fixed(NOW, ZoneOffset.UTC), new MediaMetrics());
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

    @Test
    void aHandledEventGoesNowhere() throws InterruptedException {
        consumer.process(record(TOPIC, null));

        verify(handler).handle(VALUE, "evt-1");
        assertThat(publisher.sent).isEmpty();
    }

    @Test
    void aRetryableFailureGoesToTheFirstRetryTopicWithItsDelayAndItsHeaders() throws InterruptedException {
        doThrow(new UserDeletedHandler.Retryable("storage is down", new IllegalStateException("x")))
                .when(handler)
                .handle(any(), any());

        consumer.process(record(TOPIC, null));

        assertThat(publisher.sent).hasSize(1);
        RecordingPublisher.Sent sent = publisher.sent.get(0);
        assertThat(sent.topic()).isEqualTo(TOPIC + ".retry.1");
        assertThat(sent.key()).isEqualTo("user-key");
        assertThat(sent.value()).isEqualTo(VALUE);
        assertThat(sent.headers())
                .containsEntry("event-id", "evt-1")
                .containsEntry("retry-after", Long.toString(NOW.plusSeconds(5).toEpochMilli()))
                .containsEntry("source-topic", TOPIC)
                .containsKey("error");
    }

    @Test
    void aFailureOfTheFirstRetryGoesToTheSecondWithALongerDelay() throws InterruptedException {
        doThrow(new UserDeletedHandler.Retryable("storage is down", new IllegalStateException("x")))
                .when(handler)
                .handle(any(), any());

        consumer.process(record(TOPIC + ".retry.1", Long.toString(NOW.toEpochMilli() - 1)));

        assertThat(publisher.sent).hasSize(1);
        assertThat(publisher.sent.get(0).topic()).isEqualTo(TOPIC + ".retry.2");
        assertThat(publisher.sent.get(0).headers())
                .containsEntry("retry-after", Long.toString(NOW.plusSeconds(30).toEpochMilli()));
    }

    @Test
    void aFailureOfTheSecondRetryGoesToTheDeadLetterTopic() throws InterruptedException {
        doThrow(new UserDeletedHandler.Retryable("storage is down", new IllegalStateException("x")))
                .when(handler)
                .handle(any(), any());

        consumer.process(record(TOPIC + ".retry.2", null));

        assertThat(publisher.sent).hasSize(1);
        assertThat(publisher.sent.get(0).topic()).isEqualTo(TOPIC + ".dlq");
        assertThat(publisher.sent.get(0).headers()).doesNotContainKey("retry-after");
    }

    @Test
    void aPermanentFailureGoesStraightToTheDeadLetterTopic() throws InterruptedException {
        doThrow(new UserDeletedHandler.Permanent("not an event", new IllegalArgumentException("x")))
                .when(handler)
                .handle(any(), any());

        consumer.process(record(TOPIC, null));

        assertThat(publisher.sent).hasSize(1);
        assertThat(publisher.sent.get(0).topic()).isEqualTo(TOPIC + ".dlq");
        assertThat(publisher.sent.get(0).headers()).containsEntry("source-topic", TOPIC);
    }

    @Test
    void whenEvenTheHandOverFailsTheRecordIsNotConsumed() {
        doThrow(new UserDeletedHandler.Permanent("not an event", new IllegalArgumentException("x")))
                .when(handler)
                .handle(any(), eq(null));
        publisher.refuses = true;
        ConsumerRecord<byte[], byte[]> noEventId = new ConsumerRecord<>(TOPIC, 0, 1L, null, VALUE);

        assertThatThrownBy(() -> consumer.process(noEventId)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theLevelOfATopicFollowsItsSuffix() {
        assertThat(UserDeletedConsumer.levelOf(TOPIC)).isZero();
        assertThat(UserDeletedConsumer.levelOf(TOPIC + ".retry.1")).isEqualTo(1);
        assertThat(UserDeletedConsumer.levelOf(TOPIC + ".retry.2")).isEqualTo(2);
    }
}
