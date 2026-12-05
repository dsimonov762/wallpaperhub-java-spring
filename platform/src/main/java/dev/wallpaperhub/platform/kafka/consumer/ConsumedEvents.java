package dev.wallpaperhub.platform.kafka.consumer;

import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * The dedupe of consumed events: {@code dedup:<service>:{eventId}}, set with NX and a time to live (keys.yaml, README 5.6), so an event that is delivered twice is
 * handled once.
 */
public class ConsumedEvents {

    private final StringRedisTemplate redis;
    private final String service;
    private final Duration ttl;

    public ConsumedEvents(StringRedisTemplate redis, String service, Duration ttl) {
        this.redis = redis;
        this.service = service;
        this.ttl = ttl;
    }

    private String key(String eventId) {
        return "dedup:" + service + ":" + eventId;
    }

    /** True for the first caller of an event id, false when it has been claimed already. */
    public boolean claim(String eventId) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key(eventId), "1", ttl));
    }

    /** Gives the claim back, because the work that it guarded failed and has to be done again. */
    public void release(String eventId) {
        redis.delete(key(eventId));
    }
}
