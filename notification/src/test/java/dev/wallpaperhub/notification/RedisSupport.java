package dev.wallpaperhub.notification;

import java.time.Duration;
import java.util.Set;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/** One real Redis for the tests of the stores (the keys of contracts/db-schema/redis/keys.yaml), started once and emptied for every test. */
public final class RedisSupport {

    // the version of the template's docker-compose.yml
    private static final String IMAGE = "redis:8.10.3-trixie";

    private static GenericContainer<?> container;
    private static StringRedisTemplate redis;

    private RedisSupport() {}

    public static boolean dockerAvailable() {
        // Docker Desktop sometimes answers late, and a test that finds no Docker skips itself without a word: ask again
        // first
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                if (DockerClientFactory.instance().isDockerAvailable()) {
                    return true;
                }
            } catch (RuntimeException e) {
                // not available this time
            }
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /** A template on the Redis with no key in it: it is emptied again for every call. */
    public static synchronized StringRedisTemplate freshRedis() {
        if (container == null) {
            container = new GenericContainer<>(DockerImageName.parse(IMAGE)).withExposedPorts(6379);
            // a container that starts but never answers is replaced: three attempts of 30 s each
            container.withStartupAttempts(3).withStartupTimeout(Duration.ofSeconds(30));
            container.start();
            LettuceConnectionFactory factory =
                    new LettuceConnectionFactory(container.getHost(), container.getMappedPort(6379));
            factory.afterPropertiesSet();
            redis = new StringRedisTemplate(factory);
            redis.afterPropertiesSet();
        }
        Set<String> keys = redis.keys("*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
        return redis;
    }
}
