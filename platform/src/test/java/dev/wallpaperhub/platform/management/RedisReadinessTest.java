package dev.wallpaperhub.platform.management;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Nothing listens where Redis should be. */
class RedisReadinessTest {

    private LettuceConnectionFactory factory;

    @BeforeEach
    void setUp() {
        factory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration("127.0.0.1", 1),
                LettuceClientConfiguration.builder()
                        .commandTimeout(Duration.ofMillis(200))
                        .build());
        factory.afterPropertiesSet();
    }

    @AfterEach
    void tearDown() {
        factory.destroy();
    }

    @Test
    void readinessIsFalseUntilRedisHasBeenReached() {
        StringRedisTemplate redis = new StringRedisTemplate(factory);
        redis.afterPropertiesSet();

        assertThat(new RedisReadiness(redis).ready()).isFalse();
    }
}
