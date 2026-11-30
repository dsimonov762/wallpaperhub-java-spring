package dev.wallpaperhub.media.asset;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class UlidTest {

    /** The pattern of {@code AssetId} in common.yaml, without {@code ast_}. */
    private static final Pattern FORMAT = Pattern.compile("^[0-9A-HJKMNP-TV-Z]{26}$");

    @Test
    void anIdHasTheFormatOfTheContract() {
        for (int i = 0; i < 200; i++) {
            assertThat(Ulid.next(Instant.parse("2026-11-29T10:00:00Z"))).matches(FORMAT);
        }
    }

    @Test
    void idsAreUniqueAndSortByTime() {
        Set<String> seen = new HashSet<>();
        String previous = "";
        for (int second = 0; second < 50; second++) {
            String id = Ulid.next(Instant.parse("2026-11-29T10:00:00Z").plusSeconds(second));

            assertThat(seen.add(id)).isTrue();
            assertThat(id.compareTo(previous)).isPositive();
            previous = id;
        }
    }

    @Test
    void theFirstTenCharactersAreTheTime() {
        // 2026-11-29T10:00:00Z twice, with different random parts
        String a = Ulid.next(Instant.parse("2026-11-29T10:00:00Z"));
        String b = Ulid.next(Instant.parse("2026-11-29T10:00:00Z"));

        assertThat(a.substring(0, 10)).isEqualTo(b.substring(0, 10));
        assertThat(a).isNotEqualTo(b);
    }
}
