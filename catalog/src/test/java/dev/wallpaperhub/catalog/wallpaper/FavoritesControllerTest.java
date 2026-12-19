package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

/** The checks of the parameters of the favorites endpoints; what is found is WallpaperFavoritesTest's and WallpaperStoreTest's. */
class FavoritesControllerTest {

    private FakeWallpaperStore store;
    private WallpaperController wallpapers;
    private FavoritesController favorites;
    private Authentication alice;

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        WallpaperService service = Fixtures.service(store);
        wallpapers = new WallpaperController(service, Fixtures.idempotent(service), ViewCounter.NONE);
        favorites = new FavoritesController(service);
        alice = new UsernamePasswordAuthenticationToken(Fixtures.ALICE, null, List.of());
        store.add(Fixtures.published(1, "2026-11-01T10:00:00Z", "NATURE", List.of("forest"), Fixtures.BOB, 3840));
    }

    private static List<String> fields(Throwable failure) {
        ValidationFailedException e = (ValidationFailedException) failure;
        return e.issues().stream().map(Issue::field).toList();
    }

    @Test
    void favoriteAndUnfavoriteAnswerWithTheState() {
        FavoriteState favorited = wallpapers.favorite(alice, Fixtures.id(1));
        FavoriteState removed = wallpapers.unfavorite(alice, Fixtures.id(1));

        assertThat(favorited).isEqualTo(new FavoriteState(Fixtures.id(1), true, 1));
        assertThat(removed).isEqualTo(new FavoriteState(Fixtures.id(1), false, 0));
    }

    @Test
    void theListIsTheCallersOwn() {
        wallpapers.favorite(alice, Fixtures.id(1));

        FavoritesPage page = favorites.list(alice, 20, null);

        assertThat(page.items()).hasSize(1);
        assertThat(page.size()).isEqualTo(20);
    }

    @Test
    void aSizeAboveTheMaximumIsRefusedNotClamped() {
        Throwable failure = catchThrowable(() -> favorites.list(alice, 101, null));

        assertThat(Fixtures.status(failure)).isEqualTo(400);
        assertThat(Fixtures.code(failure)).isEqualTo("pagination.size-too-large");
    }

    @Test
    void aSizeBelowOneAndACursorOfTheWrongLengthAreNamed() {
        String tooLong = "a".repeat(513);

        Throwable small = catchThrowable(() -> favorites.list(alice, 0, null));
        Throwable empty = catchThrowable(() -> favorites.list(alice, 20, ""));
        Throwable lengthy = catchThrowable(() -> favorites.list(alice, 20, tooLong));

        assertThat(fields(small)).containsExactly("size");
        assertThat(fields(empty)).containsExactly("cursor");
        assertThat(fields(lengthy)).containsExactly("cursor");
    }

    @Test
    void aCursorThatThisServiceDidNotWriteIsRefused() {
        Throwable failure = catchThrowable(() -> favorites.list(alice, 20, "garbage"));

        assertThat(Fixtures.status(failure)).isEqualTo(400);
        assertThat(Fixtures.code(failure)).isEqualTo("pagination.invalid-cursor");
    }

    @Test
    void aSubjectThatIsNotAUuidIsForbidden() {
        Authentication odd = new UsernamePasswordAuthenticationToken("service-account", null, List.of());

        Throwable failure = catchThrowable(() -> favorites.list(odd, 20, null));

        assertThat(Fixtures.status(failure)).isEqualTo(403);
    }
}
