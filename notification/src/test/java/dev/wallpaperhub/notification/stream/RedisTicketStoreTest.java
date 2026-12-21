package dev.wallpaperhub.notification.stream;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.RedisSupport;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.data.redis.core.StringRedisTemplate;

/** {@code stream-ticket:{ticket}} on a real Redis: one use, 30 seconds. */
@EnabledIf("dev.wallpaperhub.notification.RedisSupport#dockerAvailable")
class RedisTicketStoreTest {

    private StringRedisTemplate redis;
    private RedisTicketStore store;

    @BeforeEach
    void setUp() {
        redis = RedisSupport.freshRedis();
        store = new RedisTicketStore(redis, Duration.ofSeconds(30));
    }

    @Test
    void aTicketIsLongAndDifferentEveryTime() {
        String one = store.issue(Fixtures.ALICE);
        String two = store.issue(Fixtures.ALICE);

        assertThat(one).hasSizeGreaterThanOrEqualTo(16).isNotEqualTo(two);
    }

    @Test
    void aTicketWorksOnceAndGivesTheUser() {
        String ticket = store.issue(Fixtures.ALICE);

        assertThat(store.redeem(ticket)).contains(Fixtures.ALICE);
        assertThat(store.redeem(ticket)).isEmpty();
        assertThat(redis.hasKey("stream-ticket:" + ticket)).isFalse();
    }

    @Test
    void aTicketLivesThirtySeconds() {
        String ticket = store.issue(Fixtures.ALICE);

        Long seconds = redis.getExpire("stream-ticket:" + ticket);

        assertThat(seconds).isBetween(1L, 30L);
    }

    @Test
    void aTicketThatIsOverIsGone() throws InterruptedException {
        RedisTicketStore quick = new RedisTicketStore(redis, Duration.ofMillis(100));
        String ticket = quick.issue(Fixtures.ALICE);

        Thread.sleep(300);

        assertThat(quick.redeem(ticket)).isEmpty();
    }

    @Test
    void nothingIsFoundForGarbage() {
        assertThat(store.redeem("nope")).isEmpty();
        assertThat(store.redeem("")).isEmpty();
        assertThat(store.redeem(null)).isEqualTo(Optional.empty());
        assertThat(store.redeem("x".repeat(500))).isEmpty();
    }
}
