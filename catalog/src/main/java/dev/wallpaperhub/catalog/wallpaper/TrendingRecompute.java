package dev.wallpaperhub.catalog.wallpaper;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bson.Document;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;

/**
 * Rebuilds {@code zset:trending} (README 6.5 and 9: every 5 minutes, written to a temporary key and renamed over the real one, so a reader
 * never sees half of it). Member is the wallpaper id, score is
 *
 * <pre>(unique viewers + 5 * favorites) / (age in hours + 2) ^ 1.5</pre>
 *
 * a gravity like the one of news sites: the unique viewers are {@code PFCOUNT hll:views:{id}}, the favorites are {@code favoriteCount}
 * of the wallpaper, and a new wallpaper with a few viewers beats an old one with many. Only {@code PUBLISHED} wallpapers with a score above 0
 * are in it. Nothing in the contract reads it (there is no trending endpoint): it is there for the day there is one.
 */
final class TrendingRecompute {

    static final String KEY = "zset:trending";
    static final String TEMPORARY_KEY = "zset:trending:tmp";

    private static final int PAGE = 500;
    private static final double FAVORITE_WEIGHT = 5.0;
    private static final double GRAVITY = 1.5;
    private static final double MILLIS_PER_HOUR = 3_600_000.0;

    private final StringRedisTemplate redis;
    private final WallpaperStore store;
    private final Clock clock;

    TrendingRecompute(StringRedisTemplate redis, WallpaperStore store, Clock clock) {
        this.redis = redis;
        this.store = store;
        this.clock = clock;
    }

    void run() {
        redis.delete(TEMPORARY_KEY);
        boolean any = false;
        String after = "";
        while (true) {
            List<Document> page = store.publishedAfter(after, PAGE);
            if (page.isEmpty()) {
                break;
            }
            Set<TypedTuple<String>> scored = new HashSet<>();
            for (Document wallpaper : page) {
                double score = score(wallpaper);
                if (score > 0) {
                    scored.add(new DefaultTypedTuple<>(wallpaper.getString("_id"), score));
                }
            }
            if (!scored.isEmpty()) {
                redis.opsForZSet().add(TEMPORARY_KEY, scored);
                any = true;
            }
            after = page.getLast().getString("_id");
        }
        if (any) {
            redis.rename(TEMPORARY_KEY, KEY);
        } else {
            redis.delete(KEY);
        }
    }

    private double score(Document wallpaper) {
        String id = wallpaper.getString("_id");
        Long viewers = redis.opsForHyperLogLog().size(RedisViewCounter.VIEWERS_PREFIX + id);
        Number favorites = wallpaper.get("favoriteCount", Number.class);
        long unique = viewers == null ? 0 : viewers;
        long favorited = favorites == null ? 0 : favorites.longValue();
        double interest = unique + FAVORITE_WEIGHT * favorited;
        if (interest <= 0) {
            return 0;
        }
        Instant created = wallpaper.getDate("createdAt").toInstant();
        double ageHours = Math.max(0, clock.millis() - created.toEpochMilli()) / MILLIS_PER_HOUR;
        return interest / Math.pow(ageHours + 2, GRAVITY);
    }
}
