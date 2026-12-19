package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.offset;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.platform.lock.RedisLock;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/** The counters, the flush, the trending job and the lock on a real Redis: the keys of contracts/db-schema/redis/keys.yaml. */
@EnabledIf("dev.wallpaperhub.catalog.wallpaper.MongoSupport#dockerAvailable")
class CountersRedisTest {

    // the version of the template's docker-compose.yml
    private static final String IMAGE = "redis:8.10.3-trixie";
    private static final Clock NOW = Clock.fixed(Instant.parse("2026-11-10T00:00:00Z"), ZoneOffset.UTC);

    private static GenericContainer<?> container;
    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;

    private FakeWallpaperStore store;

    @BeforeAll
    static void startRedis() {
        container = new GenericContainer<>(DockerImageName.parse(IMAGE)).withExposedPorts(6379);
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
        store = new FakeWallpaperStore();
        for (int n = 1; n <= 3; n++) {
            store.add(Fixtures.published(n, "2026-11-0" + n + "T10:00:00Z", "NATURE", List.of(), Fixtures.ALICE, 3840));
        }
        store.add(Fixtures.pending(4, Fixtures.ALICE));
    }

    private long viewCount(int n) {
        return ((Number) store.wallpapers.get(Fixtures.id(n)).get("viewCount")).longValue();
    }

    @Test
    void aViewIncrementsTheCounterAndAddsTheViewerToTheUniqueOnes() {
        RedisViewCounter views = new RedisViewCounter(redis, Runnable::run, NOW);

        views.record(Fixtures.id(1), Fixtures.ALICE);
        views.record(Fixtures.id(1), Fixtures.ALICE);
        views.record(Fixtures.id(1), Fixtures.BOB);

        assertThat(redis.opsForValue().get("cnt:view:" + Fixtures.id(1))).isEqualTo("3");
        assertThat(redis.opsForHyperLogLog().size("hll:views:" + Fixtures.id(1)))
                .isEqualTo(2);
    }

    @Test
    void aDeadRedisDoesNotMakeACountFail() {
        LettuceConnectionFactory dead = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration("127.0.0.1", 1),
                LettuceClientConfiguration.builder()
                        .commandTimeout(Duration.ofMillis(200))
                        .build());
        dead.afterPropertiesSet();
        try {
            StringRedisTemplate template = new StringRedisTemplate(dead);
            template.afterPropertiesSet();
            RedisViewCounter views = new RedisViewCounter(template, Runnable::run, NOW);

            assertThatCode(() -> {
                        views.record(Fixtures.id(1), Fixtures.ALICE);
                        views.record(Fixtures.id(1), Fixtures.BOB);
                    })
                    .doesNotThrowAnyException();
        } finally {
            dead.destroy();
        }
    }

    @Test
    void theFlushTakesTheCountersIntoMongoAndLeavesNothingInRedis() {
        redis.opsForValue().set("cnt:view:" + Fixtures.id(1), "5");
        redis.opsForValue().set("cnt:view:" + Fixtures.id(2), "2");
        redis.opsForValue().set("cnt:view:" + Fixtures.id(99), "9");
        redis.opsForValue().set("cnt:view:not-a-number", "x");
        redis.opsForValue().set("cnt:dl:" + Fixtures.id(1), "4");

        new CounterFlush(redis, store).run();

        assertThat(viewCount(1)).isEqualTo(5);
        assertThat(viewCount(2)).isEqualTo(2);
        assertThat(viewCount(3)).isZero();
        assertThat(redis.keys("cnt:view:*")).isEmpty();
        assertThat(redis.opsForValue().get("cnt:dl:" + Fixtures.id(1))).isEqualTo("4");
        new CounterFlush(redis, store).run();
        assertThat(viewCount(1)).isEqualTo(5);
    }

    @Test
    void aFlushThatMongoRefusesPutsTheCountsBack() {
        WallpaperStore refusing = mock(WallpaperStore.class);
        when(refusing.addViews(anyMap())).thenThrow(new IllegalStateException("mongo is down"));
        redis.opsForValue().set("cnt:view:" + Fixtures.id(1), "5");
        redis.opsForValue().set("cnt:view:" + Fixtures.id(2), "2");

        assertThatThrownBy(() -> new CounterFlush(redis, refusing).run()).hasMessage("mongo is down");

        assertThat(redis.opsForValue().get("cnt:view:" + Fixtures.id(1))).isEqualTo("5");
        assertThat(redis.opsForValue().get("cnt:view:" + Fixtures.id(2))).isEqualTo("2");
    }

    @Test
    void theFlushWritesInBatchesOf500() {
        WallpaperStore counting = mock(WallpaperStore.class);
        for (int n = 1; n <= 1_100; n++) {
            redis.opsForValue().set("cnt:view:" + Fixtures.id(n), "1");
        }

        new CounterFlush(redis, counting).run();

        verify(counting, times(3)).addViews(anyMap());
        assertThat(redis.keys("cnt:view:*")).isEmpty();
    }

    @Test
    void theTrendingSetHasThePublishedWallpapersWithInterestAndTheMostInterestingFirst() {
        // wallpaper 1: 7 favorites, 8 days and 14 hours old; wallpaper 2: 10 viewers; 3: nobody cares; 4 is not
        // published
        store.wallpapers.get(Fixtures.id(1)).put("favoriteCount", 7);
        for (int viewer = 0; viewer < 10; viewer++) {
            redis.opsForHyperLogLog().add("hll:views:" + Fixtures.id(2), "viewer-" + viewer);
        }
        redis.opsForHyperLogLog().add("hll:views:" + Fixtures.id(4), "viewer");

        new TrendingRecompute(redis, store, NOW).run();

        assertThat(redis.opsForZSet().reverseRange("zset:trending", 0, -1))
                .containsExactly(Fixtures.id(1), Fixtures.id(2));
        assertThat(redis.opsForZSet().score("zset:trending", Fixtures.id(1)))
                .isCloseTo(35 / Math.pow(206 + 2, 1.5), offset(1e-9));
        assertThat(redis.opsForZSet().score("zset:trending", Fixtures.id(2)))
                .isCloseTo(10 / Math.pow(182 + 2, 1.5), offset(1e-9));
        assertThat(redis.hasKey("zset:trending:tmp")).isFalse();
    }

    @Test
    void aNewWallpaperBeatsAnOldOneWithTheSameInterest() {
        store.wallpapers.get(Fixtures.id(1)).put("favoriteCount", 2);
        store.wallpapers.get(Fixtures.id(3)).put("favoriteCount", 2);

        new TrendingRecompute(redis, store, NOW).run();

        assertThat(redis.opsForZSet().reverseRange("zset:trending", 0, -1))
                .containsExactly(Fixtures.id(3), Fixtures.id(1));
    }

    @Test
    void theTrendingSetIsReplacedAndGoesAwayWhenNobodyIsInterestedAnyMore() {
        store.wallpapers.get(Fixtures.id(1)).put("favoriteCount", 7);
        new TrendingRecompute(redis, store, NOW).run();
        assertThat(redis.hasKey("zset:trending")).isTrue();

        store.wallpapers.get(Fixtures.id(1)).put("favoriteCount", 0);
        new TrendingRecompute(redis, store, NOW).run();

        assertThat(redis.hasKey("zset:trending")).isFalse();
        assertThat(redis.hasKey("zset:trending:tmp")).isFalse();
    }

    @Test
    void aLockedJobRunsOncePerValidityAndAgainWhenTheLockIsGone() throws InterruptedException {
        RedisLock lock = new RedisLock(redis);
        AtomicInteger runs = new AtomicInteger();
        Duration validity = Duration.ofMillis(300);
        LockedRun first = new LockedRun(lock, "test-job", validity, runs::incrementAndGet);
        LockedRun second = new LockedRun(lock, "test-job", validity, runs::incrementAndGet);

        first.run();
        second.run();
        first.run();
        assertThat(runs).hasValue(1);

        Thread.sleep(500);
        second.run();
        assertThat(runs).hasValue(2);
    }

    @Test
    void theLocksOfTwoJobsDoNotGetInEachOthersWay() {
        RedisLock lock = new RedisLock(redis);
        AtomicInteger runs = new AtomicInteger();

        new LockedRun(lock, "job-a", Duration.ofSeconds(30), runs::incrementAndGet).run();
        new LockedRun(lock, "job-b", Duration.ofSeconds(30), runs::incrementAndGet).run();

        assertThat(runs).hasValue(2);
    }
}
