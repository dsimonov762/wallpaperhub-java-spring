package dev.wallpaperhub.catalog.wallpaper;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs a job on a thread of its own, the first time after {@code initialDelay} and then every {@code interval} after the end of a run, so
 * two runs never overlap in one instance. A run that fails is logged and the next one happens as planned.
 */
final class ScheduledJob implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(ScheduledJob.class);

    private final ScheduledExecutorService thread;

    ScheduledJob(String name, Runnable job, Duration initialDelay, Duration interval) {
        this.thread = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("catalog-" + name).daemon().factory());
        Runnable run = () -> {
            try {
                job.run();
            } catch (RuntimeException e) {
                LOG.warn("the job {} failed: {}", name, e.getMessage());
            }
        };
        var _ = thread.scheduleWithFixedDelay(run, initialDelay.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        thread.shutdownNow();
    }
}
