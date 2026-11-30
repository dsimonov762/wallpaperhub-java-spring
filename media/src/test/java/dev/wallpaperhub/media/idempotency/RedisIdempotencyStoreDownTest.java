package dev.wallpaperhub.media.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.wallpaperhub.platform.problem.AppException;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Nothing listens where Redis should be: a request with an {@code Idempotency-Key} is answered 503, the cause only goes to the log. */
class RedisIdempotencyStoreDownTest {

    private LettuceConnectionFactory factory;
    private RedisIdempotencyStore store;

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
        store = new RedisIdempotencyStore(redis, JsonMapper.builder().build());
    }

    @AfterEach
    void tearDown() {
        factory.destroy();
    }

    @Test
    void everyCallIsADependencyFailureWithoutTheCauseInTheMessage() {
        StoredResponse response = new StoredResponse(202, Map.of(), "{}");

        for (Runnable call : new Runnable[] {
            () -> store.claim("alice", "k", "h"),
            () -> store.complete("alice", "k", response),
            () -> store.release("alice", "k")
        }) {
            assertThatThrownBy(call::run).isInstanceOfSatisfying(AppException.class, e -> {
                assertThat(e.status()).isEqualTo(503);
                assertThat(e.getMessage()).doesNotContain("127.0.0.1");
            });
        }
    }

    @Test
    void readinessIsFalseUntilRedisHasBeenReached() {
        StringRedisTemplate redis = new StringRedisTemplate(factory);
        redis.afterPropertiesSet();

        assertThat(new RedisReadiness(redis).ready()).isFalse();
    }
}
