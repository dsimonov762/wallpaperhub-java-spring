package dev.wallpaperhub.media.pipeline;

import dev.wallpaperhub.media.storage.Bucket;
import dev.wallpaperhub.media.storage.ObjectStorage;
import dev.wallpaperhub.media.storage.StoredObject;
import dev.wallpaperhub.platform.lock.RedisLock;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * README section 11's "orphan asset cleanup, hourly" (the job {@code orphan-assets}, the same lock as the sweep of {@link StuckAssetsJob}):
 * removes objects from the two buckets that no row points to. They come from a crash between the storage and the database (an original whose
 * row insert failed and whose removal failed too, variants written by a job whose transaction never committed, a delete that stopped half way).
 *
 * <p>It is careful, because it deletes: an object must be older than an hour (a pipeline job puts variants into the bucket seconds before it
 * commits them), must have a key of the layout this service writes ({@code {purpose}/{yyyy}/{mm}/{assetId}/{name}.{ext}}), must have no row,
 * and no more than {@value #MAX_DELETES} objects are removed per run.
 */
@Component
class OrphanObjectsJob {

    /** The layout of every key this service writes; anything else in a bucket is not ours to remove. */
    private static final Pattern LAYOUT =
            Pattern.compile("(avatar|banner|wallpaper)/\\d{4}/\\d{2}/ast_[0-9A-Za-z]{26}/[a-z0-9_]+\\.[a-z0-9]+");

    static final Duration GRACE = Duration.ofHours(1);
    static final int MAX_DELETES = 500;
    private static final int BATCH = 200;
    private static final String JOB = "orphan-assets";
    private static final Logger LOG = LoggerFactory.getLogger(OrphanObjectsJob.class);

    private final ObjectStorage storage;
    private final PipelineRepository repository;
    private final RedisLock lock;
    private final Clock clock;

    OrphanObjectsJob(ObjectStorage storage, PipelineRepository repository, RedisLock lock, Clock clock) {
        this.storage = storage;
        this.repository = repository;
        this.lock = lock;
        this.clock = clock;
    }

    /** What one run found and removed. */
    record Cleanup(int orphans, int deleted) {}

    @Scheduled(fixedDelay = 60, initialDelay = 10, timeUnit = TimeUnit.MINUTES)
    void scheduled() {
        try {
            cleanUp();
        } catch (RuntimeException e) {
            LOG.warn("the cleanup of orphan objects failed, it runs again in an hour", e);
        }
    }

    Cleanup cleanUp() {
        String token = lock.acquire(JOB, Duration.ofMinutes(10));
        if (token == null) {
            return new Cleanup(0, 0);
        }
        try {
            Instant oldEnough = clock.instant().minus(GRACE);
            int orphans = 0;
            int deleted = 0;
            for (Bucket bucket : Bucket.values()) {
                Cleanup part = cleanUp(bucket, oldEnough, deleted);
                orphans += part.orphans();
                deleted += part.deleted();
            }
            if (orphans > 0) {
                LOG.info("orphan objects: {} found, {} removed", orphans, deleted);
            }
            return new Cleanup(orphans, deleted);
        } finally {
            lock.release(JOB, token);
        }
    }

    private Cleanup cleanUp(Bucket bucket, Instant oldEnough, int deletedSoFar) {
        List<String> candidates = new ArrayList<>();
        int[] counts = {0, deletedSoFar};
        storage.scan(bucket, object -> {
            if (isCandidate(object, oldEnough)) {
                candidates.add(object.key());
                if (candidates.size() >= BATCH) {
                    flush(bucket, candidates, counts);
                }
            }
        });
        flush(bucket, candidates, counts);
        return new Cleanup(counts[0], counts[1] - deletedSoFar);
    }

    private static boolean isCandidate(StoredObject object, Instant oldEnough) {
        return object.lastModified().isBefore(oldEnough)
                && LAYOUT.matcher(object.key()).matches();
    }

    /** Removes those of the candidates that no row knows; {@code counts} is {found, removed}, and the removal stops at {@value #MAX_DELETES}. */
    private void flush(Bucket bucket, List<String> candidates, int[] counts) {
        if (candidates.isEmpty()) {
            return;
        }
        Set<String> known = bucket == Bucket.ORIGINALS
                ? repository.knownOriginals(candidates)
                : repository.knownVariants(candidates);
        for (String key : candidates) {
            if (known.contains(key)) {
                continue;
            }
            counts[0]++;
            if (counts[1] < MAX_DELETES) {
                storage.delete(bucket, key);
                counts[1]++;
            }
        }
        candidates.clear();
    }
}
