package dev.wallpaperhub.account.retention;

import dev.wallpaperhub.platform.lock.RedisLock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The retention jobs are scheduled; {@code account.retention.*} says how long rows are kept. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(RetentionProperties.class)
class RetentionConfiguration {

    /** The lock of the jobs ({@code lock:{job}}, README 11). */
    @Bean
    RedisLock redisLock(StringRedisTemplate redis) {
        return new RedisLock(redis);
    }
}
