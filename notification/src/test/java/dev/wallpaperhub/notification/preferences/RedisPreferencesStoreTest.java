package dev.wallpaperhub.notification.preferences;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.RedisSupport;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.data.redis.core.StringRedisTemplate;

/** The preferences on a real Redis: the hash {@code prefs:{user}} and the compare-and-set of its version. */
@EnabledIf("dev.wallpaperhub.notification.RedisSupport#dockerAvailable")
class RedisPreferencesStoreTest {

    private StringRedisTemplate redis;
    private RedisPreferencesStore store;

    @BeforeEach
    void setUp() {
        redis = RedisSupport.freshRedis();
        store = new RedisPreferencesStore(redis);
    }

    private static Preferences prefs(String locale, boolean email, boolean inApp, boolean digest) {
        return new Preferences(locale, email, inApp, digest, 0);
    }

    @Test
    void nothingIsStoredUntilTheFirstReplacement() {
        assertThat(store.find(Fixtures.ALICE)).isEmpty();
    }

    @Test
    void theFirstReplacementNeedsVersionZeroAndMakesVersionOne() {
        Optional<Preferences> stored = store.replace(Fixtures.ALICE, prefs("de", true, false, true), 0L, Fixtures.NOW);

        assertThat(stored).contains(new Preferences("de", true, false, true, 1));
        assertThat(store.find(Fixtures.ALICE)).isEqualTo(stored);
        assertThat(redis.opsForHash().get(RedisPreferencesStore.key(Fixtures.ALICE), "updatedAt"))
                .isEqualTo(Long.toString(Fixtures.NOW.toEpochMilli()));
    }

    @Test
    void aStaleVersionChangesNothing() {
        store.replace(Fixtures.ALICE, prefs("de", true, true, true), 0L, Fixtures.NOW);

        Preferences wanted = prefs("es", false, false, false);
        Optional<Preferences> stale = store.replace(Fixtures.ALICE, wanted, 0L, Fixtures.NOW);
        Optional<Preferences> ahead = store.replace(Fixtures.ALICE, wanted, 5L, Fixtures.NOW);

        assertThat(stale).isEmpty();
        assertThat(ahead).isEmpty();
        assertThat(store.find(Fixtures.ALICE)).contains(new Preferences("de", true, true, true, 1));
    }

    @Test
    void aStaleVersionOnPreferencesThatAreNotStoredYetIsRefusedToo() {
        assertThat(store.replace(Fixtures.ALICE, prefs("de", true, true, true), 3L, Fixtures.NOW))
                .isEmpty();
        assertThat(store.find(Fixtures.ALICE)).isEmpty();
    }

    @Test
    void withoutAVersionTheReplacementAppliesAndCountsUp() {
        store.replace(Fixtures.ALICE, prefs("de", true, true, true), null, Fixtures.NOW);

        Preferences wanted = prefs("en", false, true, false);
        Optional<Preferences> second = store.replace(Fixtures.ALICE, wanted, null, Fixtures.NOW);

        assertThat(second).contains(new Preferences("en", false, true, false, 2));
    }

    @Test
    void thePreferencesOfOneUserAreNotThoseOfAnother() {
        store.replace(Fixtures.ALICE, prefs("de", false, false, false), 0L, Fixtures.NOW);

        assertThat(store.find(Fixtures.BOB)).isEmpty();
    }

    @Test
    void thePreferencesHaveNoExpiry() {
        store.replace(Fixtures.ALICE, prefs("de", true, true, true), 0L, Fixtures.NOW);

        assertThat(redis.getExpire(RedisPreferencesStore.key(Fixtures.ALICE))).isEqualTo(-1L);
    }

    @Test
    void deletingRemovesWhatTheUserStoredAndOnlyHis() {
        store.replace(Fixtures.ALICE, prefs("de", true, true, true), 0L, Fixtures.NOW);
        store.replace(Fixtures.BOB, prefs("es", true, true, true), 0L, Fixtures.NOW);

        assertThat(store.delete(Fixtures.ALICE)).isTrue();

        assertThat(store.find(Fixtures.ALICE)).isEmpty();
        assertThat(store.find(Fixtures.BOB)).isPresent();
        assertThat(store.delete(Fixtures.ALICE)).isFalse();
    }
}
