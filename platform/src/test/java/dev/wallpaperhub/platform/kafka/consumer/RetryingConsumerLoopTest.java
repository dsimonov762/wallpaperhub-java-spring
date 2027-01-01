package dev.wallpaperhub.platform.kafka.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.platform.kafka.EventPublisher;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The loop of {@link RetryingConsumer} (poll, handle, commit, rewind after a failure, lag, stop) against a consumer that is a mock: no broker, so the
 * loop can be made to fail at the points where it is hard to make a real broker fail. What happens to one record is in {@link RetryingConsumerTest}.
 */
@Timeout(30)
class RetryingConsumerLoopTest {

    private static final String TOPIC = "account.user.deleted.v1";
    private static final TopicPartition PARTITION = new TopicPartition(TOPIC, 0);
    private static final Duration SHORT = Duration.ofMillis(10);

    /** A clock the test moves. */
    private static final class MovableClock extends Clock {

        private volatile Instant now = Instant.parse("2027-01-01T10:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }
    }

    private final AtomicInteger polls = new AtomicInteger();
    /** What the next polls return, one entry per poll; when it is empty a poll returns no records. */
    private final ConcurrentLinkedQueue<ConsumerRecords<byte[], byte[]>> batches = new ConcurrentLinkedQueue<>();

    private final MovableClock clock = new MovableClock();
    private final EventHandler handler = mock(EventHandler.class);
    private final EventPublisher publisher = mock(EventPublisher.class);
    private final LagListener lag = mock(LagListener.class);

    private Consumer<byte[], byte[]> kafka;
    private RetryingConsumer consumer;

    @BeforeEach
    @SuppressWarnings("unchecked") // a mock of a generic interface
    void setUp() {
        kafka = mock(Consumer.class);
        when(kafka.poll(any(Duration.class))).thenAnswer(invocation -> {
            polls.incrementAndGet();
            Thread.sleep(1); // a real poll waits for records; this keeps the loop from spinning
            ConsumerRecords<byte[], byte[]> batch = batches.poll();
            return batch == null ? ConsumerRecords.<byte[], byte[]>empty() : batch;
        });
        consumer = loopOver(() -> kafka);
    }

    @AfterEach
    void stop() {
        consumer.stop();
    }

    @Test
    void subscribesToTheTopicAndItsTwoRetryTopics() {
        consumer.start();

        verify(kafka, timeout(5000)).subscribe(List.of(TOPIC, TOPIC + ".retry.1", TOPIC + ".retry.2"));
    }

    @Test
    void commitsTheNextOffsetOnceTheHandlerHasReturned() {
        batches.add(batchOf(record(5L)));

        consumer.start();

        verify(kafka, timeout(5000)).commitSync(Map.of(PARTITION, new OffsetAndMetadata(6L)));
        verify(handler).handle(eq(TOPIC), any(), eq("evt-1"));
    }

    @Test
    void anEventHandedOnToARetryTopicIsCommittedToo() {
        doThrow(new RetryableException("storage is down", null)).when(handler).handle(any(), any(), any());
        doReturn(CompletableFuture.completedFuture(null)).when(publisher).send(any(), any(), any(), any());
        batches.add(batchOf(record(7L)));

        consumer.start();

        verify(kafka, timeout(5000)).commitSync(Map.of(PARTITION, new OffsetAndMetadata(8L)));
        verify(publisher).send(eq(TOPIC + ".retry.1"), any(), any(), any());
    }

    @Test
    void ifEvenTheHandOverFailsNothingIsCommittedAndTheConsumerGoesBackToItsLastCommit() {
        doThrow(new RetryableException("storage is down", null)).when(handler).handle(any(), any(), any());
        CompletableFuture<Object> refused = CompletableFuture.failedFuture(new KafkaException("not enough replicas"));
        doReturn(refused).when(publisher).send(any(), any(), any(), any());
        when(kafka.assignment()).thenReturn(Set.of(PARTITION));
        when(kafka.committed(Set.of(PARTITION))).thenReturn(Map.of(PARTITION, new OffsetAndMetadata(3L)));
        batches.add(batchOf(record(5L)));

        consumer.start();

        verify(kafka, timeout(5000)).seek(PARTITION, 3L);
        verify(kafka, never()).commitSync(anyMap());
        assertThat(consumer.isRunning()).isTrue(); // it tries again, it does not stop
    }

    @Test
    void withoutACommitTheConsumerGoesBackToTheBeginningOfThePartition() {
        doThrow(new RetryableException("storage is down", null)).when(handler).handle(any(), any(), any());
        CompletableFuture<Object> refused = CompletableFuture.failedFuture(new KafkaException("not enough replicas"));
        doReturn(refused).when(publisher).send(any(), any(), any(), any());
        when(kafka.assignment()).thenReturn(Set.of(PARTITION));
        when(kafka.committed(Set.of(PARTITION))).thenReturn(Map.of());
        batches.add(batchOf(record(5L)));

        consumer.start();

        verify(kafka, timeout(5000)).seekToBeginning(Set.of(PARTITION));
    }

    @Test
    @SuppressWarnings("unchecked") // a mock of a generic class
    void afterAFailedHandOverTheRestOfTheBatchIsNeitherHandledNorCommitted() {
        doThrow(new RetryableException("storage is down", null)).when(handler).handle(any(), any(), eq("evt-1"));
        CompletableFuture<Object> refused = CompletableFuture.failedFuture(new KafkaException("not enough replicas"));
        doReturn(refused).when(publisher).send(any(), any(), any(), any());
        when(kafka.assignment()).thenReturn(Set.of(PARTITION));
        when(kafka.committed(Set.of(PARTITION))).thenReturn(Map.of(PARTITION, new OffsetAndMetadata(5L)));
        ConsumerRecord<byte[], byte[]> second = record(6L);
        second.headers().remove("event-id").add("event-id", "evt-2".getBytes(StandardCharsets.UTF_8));
        ConsumerRecords<byte[], byte[]> batch = mock(ConsumerRecords.class);
        when(batch.iterator()).thenReturn(List.of(record(5L), second).iterator());
        batches.add(batch);

        consumer.start();

        await().atMost(Duration.ofSeconds(5)).until(() -> polls.get() >= 2); // the loop is past the batch
        verify(handler, never()).handle(any(), any(), eq("evt-2"));
        verify(kafka, never()).commitSync(anyMap()); // a commit of offset 7 would lose the first record
    }

    @Test
    void aWakeupDoesNotStopTheLoop() {
        doThrow(new WakeupException())
                .doAnswer(invocation -> {
                    polls.incrementAndGet();
                    return ConsumerRecords.<byte[], byte[]>empty();
                })
                .when(kafka)
                .poll(any(Duration.class));

        consumer.start();

        await().atMost(Duration.ofSeconds(5)).until(() -> polls.get() >= 3);
        assertThat(consumer.isRunning()).isTrue();
    }

    @Test
    void reportsHowFarBehindItIsAtMostEveryTenSeconds() {
        when(kafka.assignment()).thenReturn(Set.of(PARTITION));
        when(kafka.endOffsets(eq(Set.of(PARTITION)), any(Duration.class))).thenReturn(Map.of(PARTITION, 15L));
        when(kafka.position(eq(PARTITION), any(Duration.class))).thenReturn(10L);

        consumer.start();

        verify(lag, timeout(5000)).lag("media", TOPIC, 5L);
        int seen = polls.get();
        await().atMost(Duration.ofSeconds(5)).until(() -> polls.get() >= seen + 5);
        verify(lag, times(1)).lag("media", TOPIC, 5L); // the clock has not moved

        clock.advance(Duration.ofSeconds(10));

        verify(lag, timeout(5000).times(2)).lag("media", TOPIC, 5L);
    }

    @Test
    void doesNotMeasureBeforeThePartitionsAreAssigned() {
        when(kafka.assignment()).thenReturn(Set.of());

        consumer.start();

        await().atMost(Duration.ofSeconds(5)).until(() -> polls.get() >= 5);
        verify(lag, never()).lag(any(), any(), anyLong());
    }

    @Test
    void aLagThatCannotBeMeasuredIsNoReasonToStopOrToRewind() {
        when(kafka.assignment()).thenReturn(Set.of(PARTITION));
        when(kafka.endOffsets(any(), any(Duration.class))).thenThrow(new KafkaException("broker is away"));

        consumer.start();

        await().atMost(Duration.ofSeconds(5)).until(() -> polls.get() >= 5);
        assertThat(consumer.isRunning()).isTrue();
        verify(kafka, never()).seek(any(), anyLong());
    }

    @Test
    void stopWakesTheConsumerUpEndsTheThreadAndClosesTheConsumer() {
        consumer.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> polls.get() >= 1);

        consumer.stop();

        assertThat(consumer.isRunning()).isFalse();
        verify(kafka).wakeup();
        verify(kafka, timeout(5000)).close();
    }

    @Test
    void startingTwiceStartsOneThread() {
        AtomicInteger created = new AtomicInteger();
        RetryingConsumer twice = loopOver(() -> {
            created.incrementAndGet();
            return kafka;
        });

        twice.start();
        twice.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> polls.get() >= 2);
        twice.stop();

        assertThat(created).hasValue(1);
    }

    @Test
    void aConsumerThatCannotBeCreatedEndsTheThreadAndTheConsumerIsNotRunning() {
        RetryingConsumer broken = loopOver(() -> {
            throw new KafkaException("bootstrap servers are not valid");
        });

        broken.start();

        await().atMost(Duration.ofSeconds(5)).until(() -> !broken.isRunning());
    }

    private RetryingConsumer loopOver(Supplier<Consumer<byte[], byte[]>> source) {
        ConsumerSettings settings = new ConsumerSettings(
                "kafka:29092",
                "media",
                "media-user-deleted",
                List.of(TOPIC),
                Duration.ofSeconds(5),
                Duration.ofSeconds(30),
                Duration.ofSeconds(1));
        return new RetryingConsumer(settings, handler, publisher, clock, lag, source, SHORT);
    }

    private static ConsumerRecord<byte[], byte[]> record(long offset) {
        ConsumerRecord<byte[], byte[]> record =
                new ConsumerRecord<>(TOPIC, 0, offset, "key".getBytes(StandardCharsets.UTF_8), new byte[] {1, 2, 3});
        record.headers().add("event-id", "evt-1".getBytes(StandardCharsets.UTF_8));
        return record;
    }

    @SuppressWarnings("unchecked") // a mock of a generic class
    private static ConsumerRecords<byte[], byte[]> batchOf(ConsumerRecord<byte[], byte[]> record) {
        ConsumerRecords<byte[], byte[]> batch = mock(ConsumerRecords.class);
        when(batch.iterator()).thenReturn(List.of(record).iterator());
        return batch;
    }
}
