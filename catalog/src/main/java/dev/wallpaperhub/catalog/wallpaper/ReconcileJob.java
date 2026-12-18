package dev.wallpaperhub.catalog.wallpaper;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs the {@link IndexReconciler} on a thread of its own, the first time after {@code initialDelay} (a restart is when changes were
 * lost) and then every {@code interval} after the end of a run, so two runs never overlap in one instance. A run that fails is logged.
 */
class ReconcileJob implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(ReconcileJob.class);

    private final ScheduledExecutorService thread;

    ReconcileJob(IndexReconciler reconciler, Duration initialDelay, Duration interval) {
        this.thread = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("catalog-reconcile").daemon().factory());
        Runnable run = () -> {
            try {
                reconciler.run();
            } catch (RuntimeException e) {
                LOG.warn("the search index could not be compared with MongoDB: {}", e.getMessage());
            }
        };
        var _ = thread.scheduleWithFixedDelay(run, initialDelay.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        thread.shutdownNow();
    }
}
