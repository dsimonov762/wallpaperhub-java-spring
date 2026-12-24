package dev.wallpaperhub.notification.digest;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.RedisSupport;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.data.redis.core.StringRedisTemplate;

/** The walk over the users on a real Redis: the keys of contracts/db-schema/redis/keys.yaml. */
@EnabledIf("dev.wallpaperhub.notification.RedisSupport#dockerAvailable")
class RedisDigestRecipientsTest {

    private StringRedisTemplate redis;
    private RedisDigestRecipients recipients;

    @BeforeEach
    void start() {
        redis = RedisSupport.freshRedis();
        recipients = new RedisDigestRecipients(redis);
    }

    private List<String> users() {
        List<String> found = new ArrayList<>();
        recipients.forEach(found::add);
        return found;
    }

    @Test
    void nobodyKnownIsNobodyVisited() {
        assertThat(users()).isEmpty();
    }

    @Test
    void everyUserWithAnInboxIsVisitedOnceAndTheUnreadSetsAreNotUsers() {
        redis.opsForZSet().add("inbox:" + Fixtures.ALICE, "ntf_1", 1);
        redis.opsForZSet().add("inbox:unread:" + Fixtures.ALICE, "ntf_1", 1);
        redis.opsForZSet().add("inbox:" + Fixtures.BOB, "ntf_2", 1);

        assertThat(users()).containsExactlyInAnyOrder(Fixtures.ALICE, Fixtures.BOB);
    }

    @Test
    void aUserWithOnlyPreferencesIsVisitedAndAUserWithBothOnlyOnce() {
        redis.opsForZSet().add("inbox:" + Fixtures.ALICE, "ntf_1", 1);
        redis.opsForHash().put("prefs:" + Fixtures.ALICE, "digest", "1");
        redis.opsForHash().put("prefs:" + Fixtures.BOB, "digest", "1");

        assertThat(users()).containsExactlyInAnyOrder(Fixtures.ALICE, Fixtures.BOB);
    }

    @Test
    void manyMoreUsersThanOneScanBatchAreAllVisited() {
        for (int i = 0; i < 1200; i++) {
            redis.opsForZSet().add("inbox:user-" + i, "ntf_1", 1);
        }

        assertThat(users()).hasSize(1200).doesNotHaveDuplicates();
    }

    @Test
    void aKeyOfAnotherShapeIsNoUser() {
        assertThat(RedisDigestRecipients.user("inbox:unread:abc", "inbox:")).isNull();
        assertThat(RedisDigestRecipients.user("inbox:", "inbox:")).isNull();
        assertThat(RedisDigestRecipients.user("inbox:abc", "inbox:")).isEqualTo("abc");
    }
}
