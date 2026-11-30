package dev.wallpaperhub.media.idempotency;

import dev.wallpaperhub.platform.management.ReadinessCheck;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Redis has been reachable at least once (SERVICE-SPEC section 2), like the signing keys. After that a Redis that goes away does not
 * take the service out of rotation: reads and uploads without an {@code Idempotency-Key} do not need it.
 */
@Component
class RedisReadiness implements ReadinessCheck {

    private final StringRedisTemplate redis;
    private volatile boolean reached;

    RedisReadiness(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public String name() {
        return "redis";
    }

    @Override
    public boolean ready() {
        if (!reached) {
            try {
                redis.hasKey("probe:ready"); // an answer, yes or no, means that Redis is there
                reached = true;
            } catch (RuntimeException e) {
                // not reachable yet
            }
        }
        return reached;
    }
}
