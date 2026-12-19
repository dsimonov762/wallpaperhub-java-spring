package dev.wallpaperhub.catalog.wallpaper;

import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * The write-behind of the view counters (README 6.5 and 9): every {@code cnt:view:{id}} is taken with {@code GETDEL} and added to
 * {@code viewCount} of the wallpaper in MongoDB, with one bulk write for up to {@value #BATCH} wallpapers. If MongoDB does not take a batch,
 * the counts are put back into Redis (added to what was counted meanwhile) and the run fails; if Redis cannot take them back either, they are
 * lost, which is the price of a counter that is not a ledger.
 */
final class CounterFlush {

    private static final Logger LOG = LoggerFactory.getLogger(CounterFlush.class);
    private static final int BATCH = 500;

    private final StringRedisTemplate redis;
    private final WallpaperStore store;

    CounterFlush(StringRedisTemplate redis, WallpaperStore store) {
        this.redis = redis;
        this.store = store;
    }

    void run() {
        Map<String, Long> batch = new LinkedHashMap<>();
        ScanOptions options = ScanOptions.scanOptions()
                .match(RedisViewCounter.COUNTER_PREFIX + "*")
                .count(BATCH)
                .build();
        try (Cursor<String> keys = redis.scan(options)) {
            while (keys.hasNext()) {
                take(keys.next(), batch);
                if (batch.size() >= BATCH) {
                    apply(batch);
                }
            }
        }
        apply(batch);
    }

    private void take(String key, Map<String, Long> batch) {
        String value = redis.opsForValue().getAndDelete(key);
        if (value == null) {
            return;
        }
        try {
            long count = Long.parseLong(value);
            if (count > 0) {
                batch.merge(key.substring(RedisViewCounter.COUNTER_PREFIX.length()), count, Long::sum);
            }
        } catch (NumberFormatException e) {
            LOG.warn("the counter {} does not hold a number and is dropped", key);
        }
    }

    private void apply(Map<String, Long> batch) {
        if (batch.isEmpty()) {
            return;
        }
        try {
            store.addViews(batch);
        } catch (RuntimeException e) {
            batch.forEach((id, count) -> redis.opsForValue().increment(RedisViewCounter.COUNTER_PREFIX + id, count));
            throw e;
        } finally {
            batch.clear();
        }
    }
}
