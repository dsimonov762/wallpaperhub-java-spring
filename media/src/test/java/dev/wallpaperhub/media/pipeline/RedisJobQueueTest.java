package dev.wallpaperhub.media.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.platform.lock.RedisLock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/** The queue and the lock on a real Redis: the keys of contracts/db-schema/redis/keys.yaml ({@code queue:media:*}, {@code lock:{job}}). */
@EnabledIf("dev.wallpaperhub.media.pipeline.RedisJobQueueTest#dockerAvailable")
class RedisJobQueueTest {

    // the version of the template's docker-compose.yml
    private static final String IMAGE = "redis:8.10.3-trixie";

    private static GenericContainer<?> container;
    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;

    private RedisJobQueue queue;
    private RedisLock lock;

    static boolean dockerAvailable() {
        // the first container of a JVM (Ryuk) sometimes cannot be reached for a while, and Testcontainers then says "no
        // Docker":
        // ask again before the tests skip themselves without a word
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

    @BeforeAll
    static void startRedis() {
        container = new GenericContainer<>(DockerImageName.parse(IMAGE)).withExposedPorts(6379);
        // a container whose mapped port never answers is replaced: three attempts of 30 s each (it answers within
        // seconds or not at all)
        container.withStartupAttempts(3).withStartupTimeout(Duration.ofSeconds(30));
        container.start();
        factory = new LettuceConnectionFactory(container.getHost(), container.getMappedPort(6379));
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
        redis.afterPropertiesSet();
    }

    @AfterAll
    static void stopRedis() {
        if (factory != null) {
            factory.destroy();
        }
        if (container != null) {
            container.stop();
        }
    }

    @BeforeEach
    void setUp() {
        Set<String> keys = redis.keys("*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
        queue = new RedisJobQueue(redis);
        lock = new RedisLock(redis);
    }

    @Test
    void jobsComeOutInTheOrderTheyWentIn() {
        queue.enqueue("ast_A");
        queue.enqueue("ast_B");

        assertThat(queue.depth()).isEqualTo(2);
        assertThat(queue.poll()).contains(new Job("ast_A", 1));
        assertThat(queue.poll()).contains(new Job("ast_B", 1));
        assertThat(queue.poll()).isEmpty();
        assertThat(queue.depth()).isZero();
    }

    @Test
    void aJobThatIsTriedAgainGoesToTheEndWithOneMoreAttempt() {
        queue.enqueue("ast_A");
        queue.enqueue("ast_B");
        Job first = queue.poll().orElseThrow();

        queue.retry(first);

        assertThat(queue.poll()).contains(new Job("ast_B", 1));
        assertThat(queue.poll()).contains(new Job("ast_A", 2));
    }

    @Test
    void aJobThatFailedForGoodIsKeptWithItsReason() {
        queue.deadLetter(new Job("ast_A", 3), "IllegalStateException");

        List<String> dead = redis.opsForList().range("queue:media:dead", 0, -1);

        assertThat(dead).containsExactly("ast_A|3|IllegalStateException");
        assertThat(queue.depth()).isZero();
    }

    @Test
    void anEntryThatIsNotAJobIsDroppedInsteadOfFailingForever() {
        redis.opsForList().leftPush("queue:media:process", "garbage");

        assertThat(queue.poll()).isEmpty();
        assertThat(queue.depth()).isZero();
    }

    @Test
    void aLockIsHeldByOneAtATimeAndFreedOnlyByItsHolder() {
        String mine = lock.acquire("orphan-assets", Duration.ofMinutes(1));

        assertThat(mine).isNotNull();
        assertThat(lock.acquire("orphan-assets", Duration.ofMinutes(1))).isNull();

        lock.release("orphan-assets", "someone-else");
        assertThat(lock.acquire("orphan-assets", Duration.ofMinutes(1))).isNull();

        lock.release("orphan-assets", mine);
        assertThat(lock.acquire("orphan-assets", Duration.ofMinutes(1))).isNotNull();
    }

    @Test
    void aLockThatIsNeverReleasedExpires() throws InterruptedException {
        assertThat(lock.acquire("orphan-assets", Duration.ofMillis(200))).isNotNull();

        Thread.sleep(400);

        assertThat(lock.acquire("orphan-assets", Duration.ofMinutes(1))).isNotNull();
    }
}
