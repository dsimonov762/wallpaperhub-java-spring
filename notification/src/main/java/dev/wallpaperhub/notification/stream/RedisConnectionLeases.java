package dev.wallpaperhub.notification.stream;

import java.time.Duration;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * {@code conn:{user}}: a sorted set, member = connection id, score = the end of the lease in epoch milliseconds. Taking a place is
 * one Lua script (drop the expired leases, count, add), so two instances cannot both take the last place.
 */
public class RedisConnectionLeases implements ConnectionLeases {

    private static final String PREFIX = "conn:";
    private static final long KEY_TTL_SECONDS = 60;
    private static final DefaultRedisScript<Long> ACQUIRE = script("acquire-connection.lua");

    private final StringRedisTemplate redis;

    public RedisConnectionLeases(StringRedisTemplate redis) {
        this.redis = redis;
    }

    private static DefaultRedisScript<Long> script(String name) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("redis/" + name));
        script.setResultType(Long.class);
        return script;
    }

    @Override
    public boolean acquire(String userId, String connectionId, int max, long nowMillis, long leaseMillis) {
        Long taken = redis.execute(
                ACQUIRE,
                List.of(PREFIX + userId),
                Long.toString(nowMillis),
                Long.toString(nowMillis + leaseMillis),
                connectionId,
                Integer.toString(max),
                Long.toString(KEY_TTL_SECONDS));
        return taken != null && taken == 1;
    }

    @Override
    public void renew(String userId, String connectionId, long nowMillis, long leaseMillis) {
        String key = PREFIX + userId;
        redis.opsForZSet().add(key, connectionId, (double) (nowMillis + leaseMillis));
        redis.expire(key, Duration.ofSeconds(KEY_TTL_SECONDS));
    }

    @Override
    public void release(String userId, String connectionId) {
        redis.opsForZSet().remove(PREFIX + userId, connectionId);
    }
}
