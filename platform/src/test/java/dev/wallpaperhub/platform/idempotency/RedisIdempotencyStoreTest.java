package dev.wallpaperhub.platform.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.platform.idempotency.Claim.Outcome;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import tools.jackson.databind.json.JsonMapper;

/** The store on a real Redis: the layout of contracts/db-schema/redis/keys.yaml and the rules of the idempotency contract. */
@EnabledIf("dev.wallpaperhub.platform.idempotency.RedisIdempotencyStoreTest#dockerAvailable")
class RedisIdempotencyStoreTest {

    // the version of the template's docker-compose.yml
    private static final String IMAGE = "redis:8.10.3-trixie";
    private static final String ALICE = "00000000-0000-4000-8000-000000000001";
    private static final String BOB = "00000000-0000-4000-8000-000000000002";

    private static GenericContainer<?> container;
    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;

    private RedisIdempotencyStore store;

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
        store = new RedisIdempotencyStore(redis, JsonMapper.builder().build(), "test");
    }

    private static StoredResponse accepted(String id) {
        return new StoredResponse(202, Map.of("Location", "/api/v1/things/" + id), "{\"id\":\"" + id + "\"}");
    }

    @Test
    void aFreeKeyIsTakenAndLaidOutAsInTheContract() {
        Claim claim = store.claim(ALICE, "key-1", "hash-a");

        assertThat(claim.outcome()).isEqualTo(Outcome.PROCEED);
        String key = "idem:test:" + ALICE + ":key-1";
        assertThat(redis.opsForHash().entries(key))
                .containsEntry("status", "IN_PROGRESS")
                .containsEntry("request_hash", "hash-a");
        assertThat(redis.getExpire(key)).isBetween(55L, 60L);
    }

    @Test
    void aSecondRequestWhileTheFirstRunsIsInProgressAndAnotherBodyIsReused() {
        store.claim(ALICE, "key-1", "hash-a");

        assertThat(store.claim(ALICE, "key-1", "hash-a").outcome()).isEqualTo(Outcome.IN_PROGRESS);
        assertThat(store.claim(ALICE, "key-1", "hash-b").outcome()).isEqualTo(Outcome.REUSED);
    }

    @Test
    void aCompletedRequestIsReplayedForADayAndAnotherBodyIsStillReused() {
        store.claim(ALICE, "key-1", "hash-a");
        store.complete(ALICE, "key-1", accepted("thing_1"));

        Claim replay = store.claim(ALICE, "key-1", "hash-a");

        assertThat(replay.outcome()).isEqualTo(Outcome.REPLAY);
        assertThat(replay.response().status()).isEqualTo(202);
        assertThat(replay.response().headers()).containsExactly(Map.entry("Location", "/api/v1/things/thing_1"));
        assertThat(replay.response().body()).isEqualTo("{\"id\":\"thing_1\"}");
        assertThat(store.claim(ALICE, "key-1", "hash-b").outcome()).isEqualTo(Outcome.REUSED);
        String key = "idem:test:" + ALICE + ":key-1";
        assertThat(redis.opsForHash().get(key, "status")).isEqualTo("DONE");
        long day = Duration.ofHours(24).toSeconds();
        assertThat(redis.getExpire(key)).isBetween(day - 5, day);
    }

    @Test
    void aReleasedKeyCanBeTakenAgain() {
        store.claim(ALICE, "key-1", "hash-a");

        store.release(ALICE, "key-1");

        assertThat(store.claim(ALICE, "key-1", "hash-b").outcome()).isEqualTo(Outcome.PROCEED);
    }

    @Test
    void theSameKeyOfAnotherUserIsAnotherKey() {
        store.claim(ALICE, "key-1", "hash-a");

        assertThat(store.claim(BOB, "key-1", "hash-a").outcome()).isEqualTo(Outcome.PROCEED);
        assertThat(redis.keys("idem:test:*")).hasSize(2);
    }

    @Test
    void ofManyRacingRequestsExactlyOneProceeds() throws Exception {
        try (var pool = Executors.newFixedThreadPool(8)) {
            var futures = new ArrayList<Future<Outcome>>();
            for (int i = 0; i < 8; i++) {
                futures.add(
                        pool.submit(() -> store.claim(ALICE, "race", "hash-a").outcome()));
            }
            long proceeded = 0;
            for (var future : futures) {
                if (future.get() == Outcome.PROCEED) {
                    proceeded++;
                }
            }
            assertThat(proceeded).isEqualTo(1);
        }
    }
}
