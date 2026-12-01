package dev.wallpaperhub.media.pipeline;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.wallpaperhub.platform.problem.AppException;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Nothing listens where Redis should be: every call is a 503 for the caller, who decides what to do (the upload carries on, the worker waits). */
class RedisJobQueueDownTest {

    private LettuceConnectionFactory factory;
    private RedisJobQueue queue;

    @BeforeEach
    void setUp() {
        factory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration("127.0.0.1", 1),
                LettuceClientConfiguration.builder()
                        .commandTimeout(Duration.ofMillis(200))
                        .build());
        factory.afterPropertiesSet();
        StringRedisTemplate redis = new StringRedisTemplate(factory);
        redis.afterPropertiesSet();
        queue = new RedisJobQueue(redis);
    }

    @AfterEach
    void tearDown() {
        factory.destroy();
    }

    @Test
    void everyCallIsADependencyFailure() {
        assertThatThrownBy(() -> queue.enqueue("ast_A"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("status", 503);
        assertThatThrownBy(queue::poll).isInstanceOf(AppException.class).hasFieldOrPropertyWithValue("status", 503);
        assertThatThrownBy(queue::depth).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> queue.retry(new Job("ast_A", 1))).isInstanceOf(AppException.class);
    }
}
