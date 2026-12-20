package dev.wallpaperhub.notification.preferences;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration(proxyBeanMethods = false)
class PreferencesConfiguration {

    @Bean
    PreferencesStore preferencesStore(StringRedisTemplate redis) {
        return new RedisPreferencesStore(redis);
    }
}
