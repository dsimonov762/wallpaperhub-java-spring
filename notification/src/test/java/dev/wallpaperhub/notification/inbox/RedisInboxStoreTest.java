package dev.wallpaperhub.notification.inbox;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.RedisSupport;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

/** The inbox on a real Redis: the keys, the Lua scripts, the trimming and the expiry of contracts/db-schema/redis/keys.yaml. */
@EnabledIf("dev.wallpaperhub.notification.RedisSupport#dockerAvailable")
class RedisInboxStoreTest {

    private static final int KEEP = 5;

    private StringRedisTemplate redis;
    private RedisInboxStore store;

    @BeforeEach
    void setUp() {
        redis = RedisSupport.freshRedis();
        store = new RedisInboxStore(redis, JsonMapper.builder().build(), KEEP, Duration.ofDays(90));
    }

    /** The entry {@code n} of a user, made {@code n} minutes after the fixed time. */
    private Notification entry(int n, String userId) {
        Instant at = Fixtures.NOW.plus(Duration.ofMinutes(n));
        Map<String, String> data = Map.of("wallpaperId", "wp_01HXZ3R2M7P4T9W1E5Y8A0C3DF");
        NotificationType type = NotificationType.WALLPAPER_PUBLISHED;
        return new Notification(Fixtures.id(n), userId, type, "Title " + n, "Body " + n, data, false, null, at);
    }

    private List<String> ids(String userId, Boolean unread, boolean ascending, int page, int size) {
        InboxStore.Slice slice = store.page(userId, unread, ascending, page, size);
        return slice.items().stream().map(Notification::id).toList();
    }

    @Test
    void anEntryComesBackAsItWasMade() {
        store.create(entry(1, Fixtures.ALICE), "{}");

        Notification read =
                store.page(Fixtures.ALICE, null, false, 0, 20).items().get(0);

        assertThat(read).isEqualTo(entry(1, Fixtures.ALICE));
    }

    @Test
    void theInboxIsOrderedByCreationTimeEitherWay() {
        for (int n = 1; n <= 3; n++) {
            store.create(entry(n, Fixtures.ALICE), "{}");
        }

        List<String> newestFirst = ids(Fixtures.ALICE, null, false, 0, 20);
        List<String> oldestFirst = ids(Fixtures.ALICE, null, true, 0, 20);
        assertThat(newestFirst).containsExactly(Fixtures.id(3), Fixtures.id(2), Fixtures.id(1));
        assertThat(oldestFirst).containsExactly(Fixtures.id(1), Fixtures.id(2), Fixtures.id(3));
    }

    @Test
    void anInboxBelongsToItsUser() {
        store.create(entry(1, Fixtures.ALICE), "{}");
        store.create(entry(2, Fixtures.BOB), "{}");

        assertThat(ids(Fixtures.ALICE, null, false, 0, 20)).containsExactly(Fixtures.id(1));
        assertThat(ids(Fixtures.BOB, null, false, 0, 20)).containsExactly(Fixtures.id(2));
    }

    @Test
    void pagesAndTheTotalCountsEverything() {
        for (int n = 1; n <= 4; n++) {
            store.create(entry(n, Fixtures.ALICE), "{}");
        }

        InboxStore.Slice second = store.page(Fixtures.ALICE, null, false, 1, 3);

        assertThat(second.items()).extracting(Notification::id).containsExactly(Fixtures.id(1));
        assertThat(second.total()).isEqualTo(4);
    }

    @Test
    void anInboxKeepsOnlyItsNewestEntries() {
        for (int n = 1; n <= KEEP + 2; n++) {
            store.create(entry(n, Fixtures.ALICE), "{}");
        }

        assertThat(ids(Fixtures.ALICE, null, true, 0, 20))
                .containsExactly(Fixtures.id(3), Fixtures.id(4), Fixtures.id(5), Fixtures.id(6), Fixtures.id(7));
        assertThat(store.page(Fixtures.ALICE, true, true, 0, 20).total()).isEqualTo(KEEP);
    }

    @Test
    void anEntryExpiresAfterItsTimeToLive() {
        store.create(entry(1, Fixtures.ALICE), "{}");

        Long seconds = redis.getExpire(RedisInboxStore.entryKey(Fixtures.id(1)));

        assertThat(seconds)
                .isBetween(
                        Duration.ofDays(90).toSeconds() - 60,
                        Duration.ofDays(90).toSeconds());
    }

    @Test
    void markingReadTakesTheEntryOutOfTheUnreadOnes() {
        store.create(entry(1, Fixtures.ALICE), "{}");
        store.create(entry(2, Fixtures.ALICE), "{}");

        boolean done = store.markRead(Fixtures.ALICE, Fixtures.id(1), Fixtures.NOW.plusSeconds(30));

        assertThat(done).isTrue();
        assertThat(ids(Fixtures.ALICE, true, false, 0, 20)).containsExactly(Fixtures.id(2));
        assertThat(ids(Fixtures.ALICE, false, false, 0, 20)).containsExactly(Fixtures.id(1));
        assertThat(ids(Fixtures.ALICE, null, false, 0, 20)).containsExactly(Fixtures.id(2), Fixtures.id(1));
        Notification read =
                store.page(Fixtures.ALICE, false, false, 0, 20).items().get(0);
        assertThat(read.read()).isTrue();
        assertThat(read.readAt()).isEqualTo(Fixtures.NOW.plusSeconds(30));
    }

    @Test
    void markingReadAgainKeepsTheFirstTime() {
        store.create(entry(1, Fixtures.ALICE), "{}");
        store.markRead(Fixtures.ALICE, Fixtures.id(1), Fixtures.NOW.plusSeconds(30));

        boolean again = store.markRead(Fixtures.ALICE, Fixtures.id(1), Fixtures.NOW.plusSeconds(90));

        assertThat(again).isTrue();
        Notification read =
                store.page(Fixtures.ALICE, null, false, 0, 20).items().get(0);
        assertThat(read.readAt()).isEqualTo(Fixtures.NOW.plusSeconds(30));
    }

    @Test
    void anEntryOfSomebodyElseAndAnUnknownOneCannotBeMarked() {
        store.create(entry(1, Fixtures.BOB), "{}");

        assertThat(store.markRead(Fixtures.ALICE, Fixtures.id(1), Fixtures.NOW)).isFalse();
        assertThat(store.markRead(Fixtures.ALICE, Fixtures.id(9), Fixtures.NOW)).isFalse();
        assertThat(ids(Fixtures.BOB, true, false, 0, 20)).containsExactly(Fixtures.id(1));
    }

    @Test
    void anIdWhoseEntryHasExpiredIsLeftOutAndTakenOutOfTheIndexes() {
        store.create(entry(1, Fixtures.ALICE), "{}");
        store.create(entry(2, Fixtures.ALICE), "{}");
        redis.delete(RedisInboxStore.entryKey(Fixtures.id(1)));

        assertThat(ids(Fixtures.ALICE, null, false, 0, 20)).containsExactly(Fixtures.id(2));

        assertThat(redis.opsForZSet().zCard(RedisInboxStore.inboxKey(Fixtures.ALICE)))
                .isEqualTo(1);
        assertThat(redis.opsForZSet().zCard(RedisInboxStore.unreadKey(Fixtures.ALICE)))
                .isEqualTo(1);
    }

    @Test
    void deletingAnInboxRemovesTheEntriesAndBothIndexesAndNobodyElses() {
        for (int n = 1; n <= 3; n++) {
            store.create(entry(n, Fixtures.ALICE), "{}");
        }
        store.create(entry(4, Fixtures.BOB), "{}");
        store.markRead(Fixtures.ALICE, Fixtures.id(1), Fixtures.NOW);

        long removed = store.deleteAll(Fixtures.ALICE);

        assertThat(removed).isEqualTo(3);
        assertThat(ids(Fixtures.ALICE, null, true, 0, 20)).isEmpty();
        assertThat(redis.keys("*" + Fixtures.ALICE + "*")).isEmpty();
        assertThat(redis.hasKey("notif:" + Fixtures.id(1))).isFalse();
        assertThat(ids(Fixtures.BOB, null, true, 0, 20)).containsExactly(Fixtures.id(4));
    }

    @Test
    void deletingAnInboxTwiceChangesNothing() {
        store.create(entry(1, Fixtures.ALICE), "{}");
        store.deleteAll(Fixtures.ALICE);

        assertThat(store.deleteAll(Fixtures.ALICE)).isZero();
    }

    private List<String> sinceIds(String userId, String afterId, int limit) {
        return store.since(userId, afterId, limit).stream().map(Notification::id).toList();
    }

    @Test
    void sinceGivesWhatCameAfterTheEntryOldestFirst() {
        for (int n = 1; n <= 4; n++) {
            store.create(entry(n, Fixtures.ALICE), "{}");
        }

        List<String> missed = sinceIds(Fixtures.ALICE, Fixtures.id(2), 10);

        assertThat(missed).containsExactly(Fixtures.id(3), Fixtures.id(4));
    }

    @Test
    void sinceTheNewestEntryIsNothing() {
        store.create(entry(1, Fixtures.ALICE), "{}");

        assertThat(sinceIds(Fixtures.ALICE, Fixtures.id(1), 10)).isEmpty();
    }

    @Test
    void sinceIsCutAtTheLimit() {
        for (int n = 1; n <= 4; n++) {
            store.create(entry(n, Fixtures.ALICE), "{}");
        }

        assertThat(sinceIds(Fixtures.ALICE, Fixtures.id(1), 2)).containsExactly(Fixtures.id(2), Fixtures.id(3));
    }

    @Test
    void sinceAnIdThatIsNotThereGivesTheNewestOnesOldestFirst() {
        for (int n = 1; n <= 4; n++) {
            store.create(entry(n, Fixtures.ALICE), "{}");
        }

        List<String> newest = sinceIds(Fixtures.ALICE, "ntf_gone", 3);

        assertThat(newest).containsExactly(Fixtures.id(2), Fixtures.id(3), Fixtures.id(4));
    }

    @Test
    void sinceKeepsEntriesOfTheSameMillisecondThatCameAfterInTheOrderOfTheIndex() {
        Instant at = Fixtures.NOW;
        for (int n = 1; n <= 3; n++) {
            Notification same = new Notification(
                    Fixtures.id(n),
                    Fixtures.ALICE,
                    NotificationType.TEST,
                    "t",
                    "b",
                    Map.of(),
                    false,
                    null,
                    at);
            store.create(same, "{}");
        }

        assertThat(sinceIds(Fixtures.ALICE, Fixtures.id(1), 10)).containsExactly(Fixtures.id(2), Fixtures.id(3));
    }

    @Test
    void sinceNeverShowsTheEntriesOfAnotherUser() {
        store.create(entry(1, Fixtures.ALICE), "{}");
        store.create(entry(2, Fixtures.BOB), "{}");

        assertThat(sinceIds(Fixtures.ALICE, "ntf_gone", 10)).containsExactly(Fixtures.id(1));
    }
}
