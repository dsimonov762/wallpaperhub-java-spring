package dev.wallpaperhub.media.idempotency;

import dev.wallpaperhub.platform.problem.AppException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** {@link IdempotencyStore} on the shared Redis: one hash per key; 60 s while the request runs, 24 h once it is done. */
@Component
class RedisIdempotencyStore implements IdempotencyStore {

    private static final Logger LOG = LoggerFactory.getLogger(RedisIdempotencyStore.class);

    static final Duration IN_PROGRESS_TTL = Duration.ofSeconds(60);
    static final Duration DONE_TTL = Duration.ofHours(24);

    /**
     * Takes the key if it is free, in one step (a second request must never see a key without its hash); otherwise returns what is there
     * ({@code HGETALL}, a flat list of names and values).
     */
    @SuppressWarnings("rawtypes") // the script's result type is a list; Spring Data takes the class
    private static final DefaultRedisScript<List> CLAIM = new DefaultRedisScript<>("""
            if redis.call('EXISTS', KEYS[1]) == 1 then
              return redis.call('HGETALL', KEYS[1])
            end
            redis.call('HSET', KEYS[1], 'status', 'IN_PROGRESS', 'request_hash', ARGV[1])
            redis.call('EXPIRE', KEYS[1], tonumber(ARGV[2]))
            return {}
            """, List.class);

    private final StringRedisTemplate redis;
    private final JsonMapper mapper;

    RedisIdempotencyStore(StringRedisTemplate redis, JsonMapper mapper) {
        this.redis = redis;
        this.mapper = mapper;
    }

    static String redisKey(String principal, String key) {
        return "idem:media:" + principal + ":" + key;
    }

    @Override
    public Claim claim(String principal, String key, String requestHash) {
        List<?> found;
        try {
            found = redis.execute(
                    CLAIM,
                    List.of(redisKey(principal, key)),
                    requestHash,
                    Long.toString(IN_PROGRESS_TTL.toSeconds()));
        } catch (DataAccessException e) {
            throw unavailable(e);
        }
        if (found == null || found.isEmpty()) {
            return Claim.proceed();
        }
        Map<String, String> fields = new HashMap<>();
        for (int i = 0; i + 1 < found.size(); i += 2) {
            fields.put(String.valueOf(found.get(i)), String.valueOf(found.get(i + 1)));
        }
        if (!requestHash.equals(fields.get("request_hash"))) {
            return Claim.reused();
        }
        if (!"DONE".equals(fields.get("status"))) {
            return Claim.inProgress();
        }
        @SuppressWarnings("unchecked") // JSON object of strings
        Map<String, String> headers = mapper.readValue(fields.getOrDefault("response_headers", "{}"), Map.class);
        return Claim.replay(new StoredResponse(
                Integer.parseInt(fields.get("response_status")), headers, fields.get("response_body")));
    }

    @Override
    public void complete(String principal, String key, StoredResponse response) {
        String redisKey = redisKey(principal, key);
        try {
            redis.opsForHash()
                    .putAll(
                            redisKey,
                            Map.of(
                                    "status", "DONE",
                                    "response_status", Integer.toString(response.status()),
                                    "response_headers", mapper.writeValueAsString(response.headers()),
                                    "response_body", response.body()));
            redis.expire(redisKey, DONE_TTL);
        } catch (DataAccessException e) {
            throw unavailable(e);
        }
    }

    @Override
    public void release(String principal, String key) {
        try {
            redis.delete(redisKey(principal, key));
        } catch (DataAccessException e) {
            throw unavailable(e);
        }
    }

    /** The cause goes to the log, not to the caller. */
    private static AppException unavailable(DataAccessException cause) {
        LOG.warn("idempotency store failed: {}: {}", cause.getClass().getSimpleName(), cause.getMessage());
        return AppException.dependencyDown("redis");
    }
}
