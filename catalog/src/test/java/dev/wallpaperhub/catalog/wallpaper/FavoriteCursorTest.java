package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FavoriteCursorTest {

    private static final String ROW = "65f0c2a1b3d4e5f607182930";

    private static String encoded(String plain) {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        return encoder.encodeToString(plain.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void whatIsEncodedIsDecodedForTheSameUser() {
        FavoriteCursor cursor = new FavoriteCursor(1_790_000_000_123L, ROW);

        String text = cursor.encode(Fixtures.ALICE);

        assertThat(FavoriteCursor.decode(text, Fixtures.ALICE)).isEqualTo(cursor);
        assertThat(text).doesNotContain("=").hasSizeLessThanOrEqualTo(512);
    }

    @Test
    void aCursorIsOnlyForTheUserItWasMadeFor() {
        String text = new FavoriteCursor(1L, ROW).encode(Fixtures.ALICE);

        Throwable failure = catchThrowable(() -> FavoriteCursor.decode(text, Fixtures.BOB));

        assertThat(Fixtures.status(failure)).isEqualTo(400);
        assertThat(Fixtures.code(failure)).isEqualTo("pagination.invalid-cursor");
    }

    @ParameterizedTest
    @ValueSource(strings = {"!!!", "a b", "bm90LWEtY3Vyc29y", "e30"})
    void textThatIsNotACursorIsRefused(String text) {
        Throwable failure = catchThrowable(() -> FavoriteCursor.decode(text, Fixtures.ALICE));

        assertThat(Fixtures.code(failure)).isEqualTo("pagination.invalid-cursor");
    }

    @Test
    void aCursorWithAWrongPartIsRefused() {
        String user = Fixtures.ALICE;
        String[] wrong = {
            encoded("f2:" + user + ":1:" + ROW),
            encoded("f1:" + user + ":abc:" + ROW),
            encoded("f1:" + user + ":1:not-an-object-id"),
            encoded("f1:" + user + ":1:" + ROW + ":more"),
            encoded("f1:" + user + ":1"),
        };

        for (String text : wrong) {
            Throwable failure = catchThrowable(() -> FavoriteCursor.decode(text, user));

            assertThat(Fixtures.code(failure)).isEqualTo("pagination.invalid-cursor");
        }
    }
}
