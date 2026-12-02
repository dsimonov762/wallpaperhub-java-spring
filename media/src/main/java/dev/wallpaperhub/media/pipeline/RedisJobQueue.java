package dev.wallpaperhub.media.pipeline;

import dev.wallpaperhub.platform.problem.AppException;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * {@link JobQueue} on two Redis lists: {@code queue:media:process} (new jobs go in at the head, workers take from the tail, so it is first in, first
 * out) and {@code queue:media:dead} (the last 1000 jobs that failed for good). An entry is {@code assetId|attempt}.
 */
class RedisJobQueue implements JobQueue {

    static final String PENDING = "queue:media:process";
    static final String DEAD = "queue:media:dead";
    /** The same shape for the events that Kafka did not take (see {@link KafkaAssetEvents}); the entry is the asset, the kind of event follows from its status. */
    static final String EVENTS = "queue:media:events";

    static final String EVENTS_DEAD = "queue:media:events-dead";
    private static final long DEAD_KEPT = 1000;
    private static final Logger LOG = LoggerFactory.getLogger(RedisJobQueue.class);

    private final StringRedisTemplate redis;
    private final String pending;
    private final String dead;

    /** The queue of image-processing jobs. */
    RedisJobQueue(StringRedisTemplate redis) {
        this(redis, PENDING, DEAD);
    }

    RedisJobQueue(StringRedisTemplate redis, String pending, String dead) {
        this.redis = redis;
        this.pending = pending;
        this.dead = dead;
    }

    @Override
    public void enqueue(String assetId) {
        push(pending, assetId + "|1");
    }

    @Override
    public Optional<Job> poll() {
        String entry;
        try {
            entry = redis.opsForList().rightPop(pending);
        } catch (DataAccessException e) {
            throw unavailable(e);
        }
        if (entry == null) {
            return Optional.empty();
        }
        int bar = entry.indexOf('|');
        try {
            return Optional.of(new Job(entry.substring(0, bar), Integer.parseInt(entry.substring(bar + 1))));
        } catch (RuntimeException e) {
            // not ours: dropping it is better than failing on it forever
            LOG.warn("an entry of {} could not be read and was dropped: {}", pending, entry, e);
            return Optional.empty();
        }
    }

    @Override
    public void retry(Job job) {
        push(pending, job.assetId() + "|" + (job.attempt() + 1));
    }

    @Override
    public void deadLetter(Job job, String reason) {
        push(dead, job.assetId() + "|" + job.attempt() + "|" + reason);
        try {
            redis.opsForList().trim(dead, 0, DEAD_KEPT - 1);
        } catch (DataAccessException e) {
            throw unavailable(e);
        }
    }

    @Override
    public long depth() {
        try {
            Long size = redis.opsForList().size(pending);
            return size == null ? 0 : size;
        } catch (DataAccessException e) {
            throw unavailable(e);
        }
    }

    private void push(String key, String entry) {
        try {
            redis.opsForList().leftPush(key, entry);
        } catch (DataAccessException e) {
            throw unavailable(e);
        }
    }

    private static AppException unavailable(DataAccessException cause) {
        LOG.warn("the job queue failed: {}: {}", cause.getClass().getSimpleName(), cause.getMessage());
        return AppException.dependencyDown("redis");
    }
}
