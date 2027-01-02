package dev.wallpaperhub.account.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.longThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.KafkaReadiness;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.common.errors.TimeoutException;
import org.awaitility.core.ThrowingRunnable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The thread of the relay: the probe before the first batch, the waits, the backoff, and the stop. */
class OutboxRelayLoopTest {

    private static final String PROBE_TOPIC = UserEvents.PROFILE_UPDATED_TOPIC;
    private static final Duration FAST = Duration.ofMillis(5);

    private OutboxRelay relay;
    private EventPublisher publisher;
    private OutboxMetrics metrics;
    private KafkaReadiness readiness;
    private OutboxRelayLoop loop;

    @BeforeEach
    void setUp() {
        relay = mock(OutboxRelay.class);
        publisher = mock(EventPublisher.class);
        metrics = mock(OutboxMetrics.class);
        readiness = new KafkaReadiness();
    }

    @AfterEach
    void stopTheThread() {
        if (loop != null) {
            loop.stop();
        }
    }

    private OutboxRelayLoop loop(Duration pollInterval, Duration maxBackoff) {
        OutboxRelayProperties properties = new OutboxRelayProperties(
                true,
                "kafka:9092",
                "http://registry:8081",
                pollInterval,
                10,
                FAST,
                Duration.ofSeconds(45),
                maxBackoff,
                Duration.ofMinutes(1));
        loop = new OutboxRelayLoop(relay, publisher, readiness, metrics, properties);
        return loop;
    }

    private static void eventually(ThrowingRunnable assertion) {
        await().atMost(Duration.ofSeconds(5)).untilAsserted(assertion);
    }

    private static OutboxRelay.BatchResult batch(int selected, int published, int failed) {
        return new OutboxRelay.BatchResult(selected, published, failed, failed > 0);
    }

    private static long relayThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> "outbox-relay".equals(thread.getName()) && thread.isAlive())
                .count();
    }

    @Test
    void theBackoffDoublesUpToItsLimit() {
        Duration max = Duration.ofSeconds(30);
        Duration wait = Duration.ofMillis(500);
        Duration[] expected = {
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofSeconds(4),
            Duration.ofSeconds(8),
            Duration.ofSeconds(16),
            Duration.ofSeconds(30),
            Duration.ofSeconds(30)
        };
        for (Duration next : expected) {
            wait = OutboxRelayLoop.nextBackoff(wait, max);
            assertThat(wait).isEqualTo(next);
        }
    }

    @Test
    void kafkaIsProbedOnceBeforeTheFirstBatchAndThenMarkedReached() {
        when(relay.publishBatch()).thenReturn(batch(0, 0, 0));

        loop(FAST, FAST).start();

        await().atMost(Duration.ofSeconds(5)).until(readiness::reached);
        eventually(() -> verify(relay, atLeastOnce()).publishBatch());
        verify(publisher, times(1)).probe(PROBE_TOPIC);
    }

    @Test
    void aBrokerThatDoesNotAnswerTheProbeKeepsTheServiceNotReadyUntilItDoes() {
        doThrow(new TimeoutException("no metadata"))
                .doThrow(new TimeoutException("no metadata"))
                .doNothing()
                .when(publisher)
                .probe(PROBE_TOPIC);
        when(relay.publishBatch()).thenReturn(batch(0, 0, 0));

        loop(FAST, FAST).start();

        await().atMost(Duration.ofSeconds(5)).until(readiness::reached);
        verify(publisher, times(3)).probe(PROBE_TOPIC);
    }

    @Test
    void noBatchIsTriedWhileTheProbeFails() throws InterruptedException {
        doThrow(new TimeoutException("no metadata")).when(publisher).probe(PROBE_TOPIC);

        loop(FAST, FAST).start();

        eventually(() -> verify(publisher, atLeastOnce()).probe(PROBE_TOPIC));
        Thread.sleep(50);
        verify(relay, never()).publishBatch();
        assertThat(readiness.reached()).isFalse();
    }

    @Test
    void aReachedKafkaNeedsNoProbe() {
        readiness.markReached(); // an earlier probe or batch
        when(relay.publishBatch()).thenReturn(batch(1, 1, 0));

        loop(FAST, FAST).start();

        eventually(() -> verify(relay, atLeastOnce()).publishBatch());
        verify(publisher, never()).probe(PROBE_TOPIC);
        assertThat(readiness.reached()).isTrue();
    }

    @Test
    void failuresAreCountedAndEveryWaitIsLongerUpToTheLimit() {
        List<Long> calls = new CopyOnWriteArrayList<>();
        when(relay.publishBatch()).thenAnswer(invocation -> {
            calls.add(System.nanoTime());
            return batch(3, 1, 2);
        });

        loop(Duration.ofMillis(5), Duration.ofMillis(40)).start();

        await().atMost(Duration.ofSeconds(10)).until(() -> calls.size() >= 5);
        loop.stop();
        // the waits are 10, 20, 40 and 40 ms; a sleep is never shorter than asked, so these are lower bounds
        long[] minimum = {10, 20, 40, 40};
        for (int i = 0; i < minimum.length; i++) {
            Duration gap = Duration.ofNanos(calls.get(i + 1) - calls.get(i));
            assertThat(gap).isGreaterThanOrEqualTo(Duration.ofMillis(minimum[i]));
        }
        verify(metrics, atLeastOnce()).publishFailed(2);
    }

    @Test
    void aSuccessfulBatchStartsTheBackoffAgain() {
        // ten failures make the waits 2, 4, ... 1024 ms, about two seconds together. After the success the next
        // failures start at 2 ms again; a backoff that was not reset would go on with 2, 4 and 8 seconds
        AtomicInteger calls = new AtomicInteger();
        when(relay.publishBatch())
                .thenAnswer(invocation -> calls.incrementAndGet() == 11 ? batch(10, 10, 0) : batch(1, 0, 1));

        loop(Duration.ofMillis(1), Duration.ofMinutes(1)).start();

        await().atMost(Duration.ofSeconds(10)).until(() -> calls.get() >= 21);
    }

    @Test
    void aFullBatchIsFollowedByTheNextOneAtOnce() {
        // a poll interval of a minute: only a loop that does not wait after a full batch gets to the fourth call
        when(relay.publishBatch()).thenReturn(batch(10, 10, 0), batch(10, 10, 0), batch(10, 10, 0), batch(0, 0, 0));

        loop(Duration.ofMinutes(1), Duration.ofMinutes(1)).start();

        eventually(() -> verify(relay, times(4)).publishBatch());
        verify(metrics, timeout(2000).times(4)).publishFailed(0);
    }

    @Test
    void anEmptyBatchWaitsForThePollInterval() throws InterruptedException {
        when(relay.publishBatch()).thenReturn(batch(0, 0, 0));

        loop(Duration.ofMinutes(1), Duration.ofMinutes(1)).start();

        eventually(() -> verify(relay, times(1)).publishBatch());
        Thread.sleep(100);
        verify(relay, times(1)).publishBatch();
    }

    @Test
    void aBatchThatThrowsIsTriedAgainAndTheLoopKeepsRunning() {
        AtomicInteger calls = new AtomicInteger();
        when(relay.publishBatch()).thenAnswer(invocation -> {
            if (calls.incrementAndGet() <= 2) {
                throw new IllegalStateException("database down");
            }
            return batch(0, 0, 0);
        });

        loop(FAST, FAST).start();

        await().atMost(Duration.ofSeconds(5)).until(() -> calls.get() >= 4);
        assertThat(loop.isRunning()).isTrue();
        // a batch that threw counts no failed rows
        verify(metrics, never()).publishFailed(longThat(count -> count > 0));
    }

    @Test
    void startingTwiceIsOneThread() {
        when(relay.publishBatch()).thenReturn(batch(0, 0, 0));
        OutboxRelayLoop started = loop(Duration.ofMinutes(1), Duration.ofMinutes(1));

        started.start();
        started.start();

        assertThat(started.isRunning()).isTrue();
        await().atMost(Duration.ofSeconds(5)).until(() -> relayThreads() == 1);
    }

    @Test
    void stopEndsTheThreadWhileItSleepsAndClosesThePublisher() {
        when(relay.publishBatch()).thenReturn(batch(0, 0, 0));
        OutboxRelayLoop started = loop(Duration.ofMinutes(1), Duration.ofMinutes(1));
        started.start();
        eventually(() -> verify(relay).publishBatch());

        started.stop();

        assertThat(started.isRunning()).isFalse();
        assertThat(relayThreads()).isZero();
        verify(publisher).close();
    }

    @Test
    void stopInterruptsABatchThatIsRunningAndTheInterruptionIsNotAFailure() throws InterruptedException {
        CountDownLatch inBatch = new CountDownLatch(1);
        when(relay.publishBatch()).thenAnswer(invocation -> {
            inBatch.countDown();
            try {
                Thread.sleep(Duration.ofMinutes(1));
            } catch (InterruptedException e) {
                throw new IllegalStateException("interrupted", e);
            }
            return batch(0, 0, 0);
        });
        OutboxRelayLoop started = loop(FAST, FAST);
        started.start();
        assertThat(inBatch.await(5, TimeUnit.SECONDS)).isTrue();

        started.stop();

        assertThat(relayThreads()).isZero();
        verify(relay, times(1)).publishBatch(); // not tried again after the stop
    }

    @Test
    void stopWithoutStartStillClosesThePublisher() {
        OutboxRelayLoop idle = loop(FAST, FAST);

        idle.stop();

        assertThat(idle.isRunning()).isFalse();
        verify(publisher).close();
    }

    @Test
    void theSecondStopOfAStoppedLoopIsHarmless() {
        when(relay.publishBatch()).thenReturn(batch(0, 0, 0));
        OutboxRelayLoop started = loop(FAST, FAST);
        started.start();

        started.stop();
        started.stop();

        assertThat(started.isRunning()).isFalse();
        verify(publisher, times(2)).close();
    }
}
