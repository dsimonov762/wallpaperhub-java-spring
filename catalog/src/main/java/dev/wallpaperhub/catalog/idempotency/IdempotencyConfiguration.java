package dev.wallpaperhub.catalog.idempotency;

import dev.wallpaperhub.platform.idempotency.IdempotencyStore;
import dev.wallpaperhub.platform.idempotency.RedisIdempotencyStore;
import dev.wallpaperhub.platform.management.ReadinessCheck;
import dev.wallpaperhub.platform.management.RedisReadiness;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

/** The results of the creations that carry an {@code Idempotency-Key}: {@code idem:catalog:{user}:{key}}. */
@Configuration
class IdempotencyConfiguration {

    @Bean
    IdempotencyStore idempotencyStore(StringRedisTemplate redis, JsonMapper mapper) {
        return new RedisIdempotencyStore(redis, mapper, "catalog");
    }

    @Bean
    ReadinessCheck redisReadiness(StringRedisTemplate redis) {
        return new RedisReadiness(redis);
    }
}
