package dev.wallpaperhub.media.pipeline;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * The threads that take jobs from the {@link JobQueue} and hand them to the {@link ProcessingService}. A job that fails for a reason that may pass
 * is put back at the end of the queue (up to {@code media.pipeline.max-attempts} times, with a pause that grows); after that it goes to the
 * dead-letter queue and its asset is rejected with {@code OTHER}. A job that is lost (the process stops in the middle of it, Redis forgets it) is
 * found again by the {@link StuckAssetsJob}.
 */
@Component
class ProcessingWorker implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(ProcessingWorker.class);
    private static final Duration IDLE_POLL = Duration.ofSeconds(1);
    private static final Duration STOP_WAIT = Duration.ofSeconds(10);

    private final JobQueue queue;
    private final ProcessingService service;
    private final PipelineProperties properties;
    private final List<Thread> threads = new ArrayList<>();
    private volatile boolean running;

    ProcessingWorker(JobQueue queue, ProcessingService service, PipelineProperties properties) {
        this.queue = queue;
        this.service = service;
        this.properties = properties;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        for (int i = 1; i <= properties.workers(); i++) {
            Thread thread = new Thread(this::loop, "media-worker-" + i);
            thread.setDaemon(true);
            thread.start();
            threads.add(thread);
        }
        LOG.info("{} media workers started", properties.workers());
    }

    @Override
    public synchronized void stop() {
        running = false;
        long deadline = System.nanoTime() + STOP_WAIT.toNanos();
        for (Thread thread : threads) {
            try {
                thread.join(Math.max(
                        1, Duration.ofNanos(deadline - System.nanoTime()).toMillis()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        // a job that is still running is dropped; its asset is queued again by the sweep after the restart
        for (Thread thread : threads) {
            thread.interrupt();
        }
        threads.clear();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void loop() {
        while (running) {
            Optional<Job> next;
            try {
                next = queue.poll();
            } catch (RuntimeException e) {
                LOG.warn("the job queue cannot be read, trying again", e);
                pause(IDLE_POLL);
                continue;
            }
            if (next.isEmpty()) {
                pause(IDLE_POLL);
                continue;
            }
            handle(next.get());
        }
    }

    void handle(Job job) {
        try {
            ProcessingService.Result result = service.process(job.assetId());
            LOG.info("job for {} ended: {}", job.assetId(), result);
        } catch (RuntimeException e) {
            fail(job, e);
        }
    }

    private void fail(Job job, RuntimeException cause) {
        if (job.attempt() < properties.maxAttempts()) {
            LOG.warn("job for {} failed (attempt {}), it is queued again", job.assetId(), job.attempt(), cause);
            pause(properties.retryDelay().multipliedBy(job.attempt()));
            try {
                queue.retry(job);
            } catch (RuntimeException e) {
                LOG.warn("job for {} could not be queued again, the sweep will find it", job.assetId(), e);
            }
            return;
        }
        LOG.error("job for {} failed for good after {} attempts", job.assetId(), job.attempt(), cause);
        try {
            queue.deadLetter(job, cause.getClass().getSimpleName());
        } catch (RuntimeException e) {
            LOG.warn("job for {} could not be put in the dead-letter queue", job.assetId(), e);
        }
        try {
            service.giveUp(job.assetId());
        } catch (RuntimeException e) {
            LOG.warn("asset {} could not be rejected, the sweep will do it", job.assetId(), e);
        }
    }

    private void pause(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
