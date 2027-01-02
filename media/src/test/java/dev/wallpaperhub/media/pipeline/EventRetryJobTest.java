package dev.wallpaperhub.media.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EventRetryJobTest {

    private static final EventsProperties PROPERTIES = new EventsProperties(
            true, "kafka:29092", "http://registry", Duration.ofSeconds(5), Duration.ofSeconds(60), 3);

    private JobQueue queue;
    private AssetEvents events;
    private EventRetryJob job;

    @BeforeEach
    void setUp() {
        queue = mock(JobQueue.class);
        events = mock(AssetEvents.class);
        job = new EventRetryJob(queue, events, PROPERTIES);
    }

    @Test
    void everyWaitingEventIsDeliveredUntilTheQueueIsEmpty() {
        when(queue.poll())
                .thenReturn(Optional.of(new Job("ast_A", 1)))
                .thenReturn(Optional.of(new Job("ast_B", 2)))
                .thenReturn(Optional.empty());

        assertThat(job.retry()).isEqualTo(2);

        verify(events).deliver("ast_A");
        verify(events).deliver("ast_B");
        verify(queue, never()).retry(any());
    }

    @Test
    void anEventThatStillFailsGoesBackOneAttemptFurtherAndTheRunStops() {
        when(queue.poll()).thenReturn(Optional.of(new Job("ast_A", 1))).thenReturn(Optional.of(new Job("ast_B", 1)));
        doThrow(new IllegalStateException("broker is away")).when(events).deliver("ast_A");

        assertThat(job.retry()).isZero();

        verify(queue).retry(new Job("ast_A", 1));
        verify(events, never()).deliver("ast_B"); // the broker is away: the next run, not this one
    }

    @Test
    void anEventThatFailedOnTheLastAttemptIsParked() {
        when(queue.poll()).thenReturn(Optional.of(new Job("ast_A", 3)));
        doThrow(new IllegalStateException("broker is away")).when(events).deliver("ast_A");

        job.retry();

        verify(queue).deadLetter(new Job("ast_A", 3), "IllegalStateException");
        verify(queue, never()).retry(any());
    }

    @Test
    void aQueueThatCannotBeReadIsNotAnErrorOfTheSchedule() {
        when(queue.poll()).thenThrow(new IllegalStateException("redis is away"));

        job.scheduled();

        verify(events, never()).deliver(any());
    }
}
