package dev.wallpaperhub.media.users;

import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;

/** The dedupe of consumed events: {@code dedup:media:{eventId}}, set with NX and a time to live (keys.yaml, README 5.6), so an event that is delivered twice is handled once. */
class ConsumedEvents {

    private final StringRedisTemplate redis;
    private final Duration ttl;

    ConsumedEvents(StringRedisTemplate redis, Duration ttl) {
        this.redis = redis;
        this.ttl = ttl;
    }

    private static String key(String eventId) {
        return "dedup:media:" + eventId;
    }

    /** True for the first caller of an event id, false when it has been claimed already. */
    boolean claim(String eventId) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key(eventId), "1", ttl));
    }

    /** Gives the claim back, because the work that it guarded failed and has to be done again. */
    void release(String eventId) {
        redis.delete(key(eventId));
    }
}
