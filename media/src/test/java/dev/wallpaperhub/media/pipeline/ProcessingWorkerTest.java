package dev.wallpaperhub.media.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.media.pipeline.ProcessingService.Result;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ProcessingWorkerTest {

    private static final PipelineProperties PROPERTIES = new PipelineProperties(
            1, 3, Duration.ZERO, Duration.ofSeconds(60), 100_000_000L, Duration.ofMinutes(5), Duration.ofHours(1));

    private JobQueue queue;
    private ProcessingService service;
    private ProcessingWorker worker;

    @BeforeEach
    void setUp() {
        queue = mock(JobQueue.class);
        service = mock(ProcessingService.class);
        worker = new ProcessingWorker(queue, service, PROPERTIES);
    }

    @Test
    void aJobThatSucceedsIsNotQueuedAgain() {
        when(service.process("ast_A")).thenReturn(Result.READY);

        worker.handle(new Job("ast_A", 1));

        verify(service).process("ast_A");
        verify(queue, never()).retry(any());
        verify(queue, never()).deadLetter(any(), any());
    }

    @Test
    void aJobThatFailsIsQueuedAgainUntilTheLastAttempt() {
        Job job = new Job("ast_A", 2);
        doThrow(new IllegalStateException("storage")).when(service).process("ast_A");

        worker.handle(job);

        verify(queue).retry(job);
        verify(queue, never()).deadLetter(any(), any());
        verify(service, never()).giveUp(any());
    }

    @Test
    void aJobThatFailsOnTheLastAttemptGoesToTheDeadLetterQueueAndItsAssetIsRejected() {
        Job job = new Job("ast_A", 3);
        doThrow(new IllegalStateException("storage")).when(service).process("ast_A");

        worker.handle(job);

        verify(queue).deadLetter(job, "IllegalStateException");
        verify(service).giveUp("ast_A");
        verify(queue, never()).retry(any());
    }

    @Test
    void aQueueThatFailsWhileHandlingAFailureDoesNotKillTheWorker() {
        Job job = new Job("ast_A", 1);
        doThrow(new IllegalStateException("storage")).when(service).process("ast_A");
        doThrow(new IllegalStateException("redis")).when(queue).retry(job);

        worker.handle(job);

        verify(queue).retry(job);
    }

    @Test
    void theThreadTakesJobsFromTheQueueUntilItIsStopped() {
        when(queue.poll()).thenReturn(Optional.of(new Job("ast_A", 1))).thenReturn(Optional.empty());
        when(service.process("ast_A")).thenReturn(Result.READY);

        worker.start();
        assertThat(worker.isRunning()).isTrue();
        verify(service, timeout(5000)).process("ast_A");
        worker.stop();

        assertThat(worker.isRunning()).isFalse();
    }

    @Test
    void aQueueThatCannotBeReadDoesNotStopTheThread() {
        when(queue.poll())
                .thenThrow(new IllegalStateException("redis"))
                .thenReturn(Optional.of(new Job("ast_A", 1)))
                .thenReturn(Optional.empty());
        when(service.process("ast_A")).thenReturn(Result.READY);

        worker.start();
        verify(service, timeout(10_000)).process("ast_A");
        worker.stop();
    }
}
