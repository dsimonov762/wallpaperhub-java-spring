package dev.wallpaperhub.account.user;

import dev.wallpaperhub.platform.idempotency.IdempotencyStore;
import dev.wallpaperhub.platform.idempotency.RedisIdempotencyStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

/** The results of the registrations that carry an {@code Idempotency-Key}: {@code idem:account:anon:{key}}. */
@Configuration
class IdempotencyConfiguration {

    @Bean
    IdempotencyStore idempotencyStore(StringRedisTemplate redis, JsonMapper mapper) {
        return new RedisIdempotencyStore(redis, mapper, "account");
    }
}
