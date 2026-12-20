package dev.wallpaperhub.notification;

import dev.wallpaperhub.platform.idempotency.IdempotencyStore;
import dev.wallpaperhub.platform.idempotency.RedisIdempotencyStore;
import dev.wallpaperhub.platform.management.ReadinessCheck;
import dev.wallpaperhub.platform.management.RedisReadiness;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ExceptionClassifier;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

/** What the service needs beside its features: one clock, the Redis readiness check, the 503 for a Redis that cannot be reached, the keys of idempotent requests. */
@Configuration(proxyBeanMethods = false)
class NotificationConfiguration {

    /** One clock for the service, so that tests can fix the time. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    ReadinessCheck redisReadiness(StringRedisTemplate redis) {
        return new RedisReadiness(redis);
    }

    /** Redis is the database here: one that cannot be reached is {@code 503 upstream.unavailable} on HTTP, not a 500. */
    @Bean
    ExceptionClassifier redisExceptionClassifier() {
        return failure -> {
            Throwable cause = failure;
            // a bounded walk: an exception that is its own cause (or a long loop of causes) must not hang a request
            for (int depth = 0; cause != null && depth < 10; depth++, cause = cause.getCause()) {
                if (cause instanceof DataAccessException) {
                    return AppException.dependencyDown("redis");
                }
            }
            return null;
        };
    }

    /** {@code idem:notification:{user}:{key}}, on the same Redis as everything else of this service. */
    @Bean
    IdempotencyStore idempotencyStore(StringRedisTemplate redis, JsonMapper mapper) {
        return new RedisIdempotencyStore(redis, mapper, "notification");
    }
}
