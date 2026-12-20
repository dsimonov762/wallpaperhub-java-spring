package dev.wallpaperhub.notification.inbox;

import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
class InboxConfiguration {

    /** The newest 500 entries of an inbox, each for 90 days (keys.yaml). */
    @Bean
    InboxStore inboxStore(StringRedisTemplate redis, JsonMapper mapper) {
        return new RedisInboxStore(redis, mapper, 500, Duration.ofDays(90));
    }
}
