package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.lock.RedisLock;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * The counters of views and the two jobs that go with them (README 6.5 and 9). {@code catalog.counters.enabled=false} counts nothing and
 * starts no job. {@code catalog.counters.flush-interval} (1 minute) is how often the counts go to MongoDB, {@code catalog.trending.interval}
 * (5 minutes) how often {@code zset:trending} is rebuilt; each job runs in one instance at a time ({@link LockedRun}, jobs {@code
 * counter-flush} and {@code trending}).
 */
@Configuration(proxyBeanMethods = false)
class CountersConfiguration {

    private static final String ENABLED = "catalog.counters";

    @Bean
    RedisLock redisLock(StringRedisTemplate redis) {
        return new RedisLock(redis);
    }

    @Bean
    @ConditionalOnProperty(prefix = ENABLED, name = "enabled", havingValue = "true", matchIfMissing = true)
    RedisViewCounter viewCounter(StringRedisTemplate redis, Clock clock) {
        return RedisViewCounter.running(redis, clock);
    }

    @Bean
    @ConditionalOnProperty(prefix = ENABLED, name = "enabled", havingValue = "false")
    ViewCounter noViewCounter() {
        return ViewCounter.NONE;
    }

    @Bean
    @ConditionalOnProperty(prefix = ENABLED, name = "enabled", havingValue = "true", matchIfMissing = true)
    ScheduledJob counterFlushJob(
            StringRedisTemplate redis,
            WallpaperStore store,
            RedisLock lock,
            @Value("${catalog.counters.flush-interval:1m}") Duration interval) {
        CounterFlush flush = new CounterFlush(redis, store);
        Runnable once = new LockedRun(lock, "counter-flush", interval.minusSeconds(10), flush::run);
        return new ScheduledJob("counter-flush", once, interval, interval);
    }

    @Bean
    @ConditionalOnProperty(prefix = ENABLED, name = "enabled", havingValue = "true", matchIfMissing = true)
    ScheduledJob trendingJob(
            StringRedisTemplate redis,
            WallpaperStore store,
            Clock clock,
            RedisLock lock,
            @Value("${catalog.trending.interval:5m}") Duration interval) {
        TrendingRecompute trending = new TrendingRecompute(redis, store, clock);
        Runnable once = new LockedRun(lock, "trending", interval.minusSeconds(30), trending::run);
        return new ScheduledJob("trending", once, interval, interval);
    }
}
