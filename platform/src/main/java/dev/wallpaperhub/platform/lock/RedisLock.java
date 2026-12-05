package dev.wallpaperhub.platform.lock;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * {@code lock:{job}} of keys.yaml, the lock of README 11 ("a Redis distributed lock so only one instance runs each job"): {@code SET NX PX} with a
 * random token, released only by the holder (compare and delete). Job names are unique across services.
 */
public class RedisLock {

    private static final String RELEASE_SCRIPT =
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) else return 0 end";

    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>(RELEASE_SCRIPT, Long.class);

    private final StringRedisTemplate redis;

    public RedisLock(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** The token of the lock, or {@code null} when someone else holds it. */
    public String acquire(String job, Duration validity) {
        String token = UUID.randomUUID().toString();
        Boolean taken = redis.opsForValue().setIfAbsent("lock:" + job, token, validity);
        return Boolean.TRUE.equals(taken) ? token : null;
    }

    public void release(String job, String token) {
        redis.execute(RELEASE, List.of("lock:" + job), token);
    }
}
