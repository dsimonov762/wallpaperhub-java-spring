package dev.wallpaperhub.platform.management;

import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Redis has been reachable at least once (SERVICE-SPEC section 2), like the signing keys. After that a Redis that goes away does not
 * take the service out of rotation: what needs Redis says so by itself (a request with an {@code Idempotency-Key} is a 503), the rest
 * keeps working. Each service declares the bean.
 */
public final class RedisReadiness implements ReadinessCheck {

    private final StringRedisTemplate redis;
    private volatile boolean reached;

    public RedisReadiness(StringRedisTemplate redis) {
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
