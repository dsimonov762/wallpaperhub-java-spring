package dev.wallpaperhub.notification.stream;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.RedisSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.data.redis.core.StringRedisTemplate;

/** {@code conn:{user}} on a real Redis: the limit, the leases that run out and the key that goes away. */
@EnabledIf("dev.wallpaperhub.notification.RedisSupport#dockerAvailable")
class RedisConnectionLeasesTest {

    private static final long LEASE = 45_000;

    private StringRedisTemplate redis;
    private RedisConnectionLeases leases;

    @BeforeEach
    void setUp() {
        redis = RedisSupport.freshRedis();
        leases = new RedisConnectionLeases(redis);
    }

    private long count() {
        Long size = redis.opsForZSet().zCard("conn:" + Fixtures.ALICE);
        return size == null ? 0 : size;
    }

    @Test
    void aUserGetsThreePlacesAndNotAFourth() {
        assertThat(leases.acquire(Fixtures.ALICE, "a", 3, 1_000, LEASE)).isTrue();
        assertThat(leases.acquire(Fixtures.ALICE, "b", 3, 1_000, LEASE)).isTrue();
        assertThat(leases.acquire(Fixtures.ALICE, "c", 3, 1_000, LEASE)).isTrue();

        assertThat(leases.acquire(Fixtures.ALICE, "d", 3, 1_000, LEASE)).isFalse();
        assertThat(count()).isEqualTo(3);
    }

    @Test
    void thePlacesOfOneUserDoNotCountForAnother() {
        for (String id : new String[] {"a", "b", "c"}) {
            leases.acquire(Fixtures.ALICE, id, 3, 1_000, LEASE);
        }

        assertThat(leases.acquire(Fixtures.BOB, "x", 3, 1_000, LEASE)).isTrue();
    }

    @Test
    void aPlaceThatIsGivenBackCanBeTakenAgain() {
        for (String id : new String[] {"a", "b", "c"}) {
            leases.acquire(Fixtures.ALICE, id, 3, 1_000, LEASE);
        }

        leases.release(Fixtures.ALICE, "b");

        assertThat(leases.acquire(Fixtures.ALICE, "d", 3, 1_000, LEASE)).isTrue();
    }

    @Test
    void aLeaseThatRanOutNoLongerCounts() {
        for (String id : new String[] {"a", "b", "c"}) {
            leases.acquire(Fixtures.ALICE, id, 3, 1_000, 100);
        }

        assertThat(leases.acquire(Fixtures.ALICE, "d", 3, 1_099, LEASE)).isFalse();
        assertThat(leases.acquire(Fixtures.ALICE, "d", 3, 1_100, LEASE)).isTrue();
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void aRenewedLeaseKeepsItsPlace() {
        for (String id : new String[] {"a", "b", "c"}) {
            leases.acquire(Fixtures.ALICE, id, 3, 1_000, 100);
        }

        leases.renew(Fixtures.ALICE, "a", 1_090, 100);

        assertThat(leases.acquire(Fixtures.ALICE, "d", 3, 1_150, LEASE)).isTrue();
        assertThat(redis.opsForZSet().score("conn:" + Fixtures.ALICE, "a")).isEqualTo(1_190.0);
        assertThat(redis.opsForZSet().score("conn:" + Fixtures.ALICE, "b")).isNull();
    }

    @Test
    void theKeyGoesAwayOnItsOwn() {
        leases.acquire(Fixtures.ALICE, "a", 3, 1_000, LEASE);

        Long seconds = redis.getExpire("conn:" + Fixtures.ALICE);

        assertThat(seconds).isBetween(1L, 60L);
    }
}
