package dev.wallpaperhub.media.pipeline;

import dev.wallpaperhub.platform.lock.RedisLock;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The safety net under the queue (the job {@code orphan-assets} of keys.yaml, so {@code lock:orphan-assets}): every few minutes it looks for assets
 * that are still {@code PROCESSING}. One that is older than {@code media.pipeline.stuck-after} gets a new job (its job was lost); one older than
 * {@code media.pipeline.give-up-after} is rejected with {@code OTHER}. The index {@code media_asset_stuck_idx} makes the query cheap.
 */
@Component
class StuckAssetsJob {

    private static final Logger LOG = LoggerFactory.getLogger(StuckAssetsJob.class);
    private static final String JOB = "orphan-assets";
    private static final int BATCH = 200;

    private final PipelineRepository repository;
    private final JobQueue queue;
    private final RedisLock lock;
    private final PipelineProperties properties;
    private final Clock clock;
    private final AssetEvents events;

    StuckAssetsJob(
            PipelineRepository repository,
            JobQueue queue,
            RedisLock lock,
            PipelineProperties properties,
            Clock clock,
            AssetEvents events) {
        this.repository = repository;
        this.queue = queue;
        this.lock = lock;
        this.properties = properties;
        this.clock = clock;
        this.events = events;
    }

    @Scheduled(fixedDelay = 5, initialDelay = 1, timeUnit = TimeUnit.MINUTES)
    void scheduled() {
        try {
            sweep();
        } catch (RuntimeException e) {
            LOG.warn("the sweep of stuck assets failed, it runs again", e);
        }
    }

    /** What one run did. */
    record Sweep(int queued, int rejected) {}

    /** One run: assets that got a new job, and assets that were given up. */
    Sweep sweep() {
        String token = lock.acquire(JOB, Duration.ofMinutes(2));
        if (token == null) {
            return new Sweep(0, 0);
        }
        try {
            Instant now = clock.instant();
            Instant abandoned = now.minus(properties.giveUpAfter());
            int queued = 0;
            for (String id : repository.stuck(now.minus(properties.stuckAfter()), abandoned, BATCH)) {
                queue.enqueue(id);
                queued++;
            }
            int rejected = 0;
            for (String id : repository.abandoned(abandoned, BATCH)) {
                if (repository.markRejected(id, "OTHER")) {
                    LOG.warn("asset {} never left PROCESSING and was rejected", id);
                    events.finished(id);
                    rejected++;
                }
            }
            if (queued + rejected > 0) {
                LOG.info("stuck assets: {} queued again, {} rejected", queued, rejected);
            }
            return new Sweep(queued, rejected);
        } finally {
            lock.release(JOB, token);
        }
    }
}
