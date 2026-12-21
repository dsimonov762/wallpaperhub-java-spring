package dev.wallpaperhub.notification.preferences;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * The preferences in Redis: the hash {@code prefs:{user}} of contracts/db-schema/redis/keys.yaml, with no expiry. The write checks the
 * version and counts it up in one Lua script ({@code resources/redis/replace-preferences.lua}), so two writers cannot both win.
 */
public class RedisPreferencesStore implements PreferencesStore {

    private static final DefaultRedisScript<Long> REPLACE = script();

    private final StringRedisTemplate redis;

    public RedisPreferencesStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    private static DefaultRedisScript<Long> script() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("redis/replace-preferences.lua"));
        script.setResultType(Long.class);
        return script;
    }

    static String key(String userId) {
        return "prefs:" + userId;
    }

    @Override
    public Optional<Preferences> find(String userId) {
        Map<Object, Object> hash = redis.opsForHash().entries(key(userId));
        if (hash.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Preferences(
                String.valueOf(hash.get("locale")),
                "1".equals(hash.get("email")),
                "1".equals(hash.get("inApp")),
                "1".equals(hash.get("digest")),
                Long.parseLong(String.valueOf(hash.get("version")))));
    }

    @Override
    public boolean delete(String userId) {
        return Boolean.TRUE.equals(redis.delete(key(userId)));
    }

    @Override
    public Optional<Preferences> replace(String userId, Preferences p, Long expectedVersion, Instant now) {
        Long version = redis.execute(
                REPLACE,
                List.of(key(userId)),
                expectedVersion == null ? "" : expectedVersion.toString(),
                p.locale(),
                p.email() ? "1" : "0",
                p.inApp() ? "1" : "0",
                p.digest() ? "1" : "0",
                Long.toString(now.toEpochMilli()));
        if (version == null || version < 0) {
            return Optional.empty();
        }
        return Optional.of(new Preferences(p.locale(), p.email(), p.inApp(), p.digest(), version));
    }
}
