package dev.wallpaperhub.catalog.wallpaper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * The counters of contracts/db-schema/redis/keys.yaml: {@code INCR cnt:view:{id}} (flushed to MongoDB every minute by {@link CounterFlush})
 * and {@code PFADD hll:views:{id} <viewer>} (the unique views, read by {@link TrendingRecompute}).
 *
 * <p>The two commands run on a thread of their own, behind a queue that drops what does not fit: a slow or dead Redis costs a few
 * lost views, never a slow wallpaper. A failure is logged at most once a minute.
 */
final class RedisViewCounter implements ViewCounter, AutoCloseable {

    static final String COUNTER_PREFIX = "cnt:view:";
    static final String VIEWERS_PREFIX = "hll:views:";

    private static final Logger LOG = LoggerFactory.getLogger(RedisViewCounter.class);
    private static final int QUEUE = 1_000;
    private static final Duration WARN_EVERY = Duration.ofMinutes(1);

    private final StringRedisTemplate redis;
    private final Executor executor;
    private final Clock clock;
    private final AtomicReference<Instant> lastWarning = new AtomicReference<>(Instant.MIN);

    RedisViewCounter(StringRedisTemplate redis, Executor executor, Clock clock) {
        this.redis = redis;
        this.executor = executor;
        this.clock = clock;
    }

    /** The counter as it runs in the service: one thread, a queue of 1000, and a view that does not fit is dropped. */
    static RedisViewCounter running(StringRedisTemplate redis, Clock clock) {
        ThreadPoolExecutor thread = new ThreadPoolExecutor(
                1,
                1,
                0,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(QUEUE),
                Thread.ofPlatform().name("catalog-views").daemon().factory(),
                new ThreadPoolExecutor.DiscardPolicy());
        return new RedisViewCounter(redis, thread, clock);
    }

    @Override
    public void record(String wallpaperId, String viewerId) {
        try {
            executor.execute(() -> count(wallpaperId, viewerId));
        } catch (RejectedExecutionException e) {
            // closing: the view is not counted
        }
    }

    private void count(String wallpaperId, String viewerId) {
        try {
            redis.opsForValue().increment(COUNTER_PREFIX + wallpaperId);
            redis.opsForHyperLogLog().add(VIEWERS_PREFIX + wallpaperId, viewerId);
        } catch (RuntimeException e) {
            Instant now = clock.instant();
            Instant last = lastWarning.get();
            if (now.isAfter(last.plus(WARN_EVERY)) && lastWarning.compareAndSet(last, now)) {
                LOG.warn("a view could not be counted in Redis (more are lost until it answers): {}", e.getMessage());
            }
        }
    }

    @Override
    public void close() {
        if (executor instanceof ExecutorService service) {
            service.shutdownNow();
        }
    }
}
