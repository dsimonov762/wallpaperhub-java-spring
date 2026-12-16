package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Favoriting and the list of favorites, on the fake store: the rules of the service, not the queries (WallpaperStoreTest has those). */
class WallpaperFavoritesTest {

    private static final String MODERATOR = "00000000-0000-4000-8000-000000000009";

    private FakeWallpaperStore store;
    private WallpaperService service;

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        service = Fixtures.service(store);
        for (int n = 1; n <= 5; n++) {
            String created = "2026-11-0" + n + "T10:00:00Z";
            store.add(Fixtures.published(n, created, "NATURE", List.of("forest"), Fixtures.BOB, 1920));
        }
        store.add(Fixtures.pending(6, Fixtures.ALICE));
        store.add(Fixtures.pending(7, Fixtures.BOB));
    }

    private int count(int n) {
        return store.wallpapers.get(Fixtures.id(n)).getInteger("favoriteCount");
    }

    private static List<String> ids(FavoritesPage page) {
        return page.items().stream().map(WallpaperResponse::id).toList();
    }

    @Test
    void favoritingTellsTheNewStateAndCountsTheWallpaper() {
        FavoriteState state = service.favorite(Fixtures.id(1), Fixtures.ALICE, false);

        Set<String> mine = store.favoritedBy(Fixtures.ALICE, List.of(Fixtures.id(1)));
        assertThat(state).isEqualTo(new FavoriteState(Fixtures.id(1), true, 1));
        assertThat(mine).containsExactly(Fixtures.id(1));
    }

    @Test
    void favoritingTwiceCountsOnce() {
        service.favorite(Fixtures.id(1), Fixtures.ALICE, false);

        FavoriteState again = service.favorite(Fixtures.id(1), Fixtures.ALICE, false);

        assertThat(again.favorited()).isTrue();
        assertThat(again.favoriteCount()).isEqualTo(1);
        assertThat(count(1)).isEqualTo(1);
    }

    @Test
    void everyUserCountsOnce() {
        service.favorite(Fixtures.id(1), Fixtures.ALICE, false);

        FavoriteState state = service.favorite(Fixtures.id(1), Fixtures.BOB, false);

        assertThat(state.favoriteCount()).isEqualTo(2);
    }

    @Test
    void unfavoritingLowersTheCountAndRepeatingItChangesNothing() {
        service.favorite(Fixtures.id(1), Fixtures.ALICE, false);
        service.favorite(Fixtures.id(1), Fixtures.BOB, false);

        FavoriteState first = service.unfavorite(Fixtures.id(1), Fixtures.ALICE, false);
        FavoriteState second = service.unfavorite(Fixtures.id(1), Fixtures.ALICE, false);

        assertThat(first).isEqualTo(new FavoriteState(Fixtures.id(1), false, 1));
        assertThat(second).isEqualTo(first);
        assertThat(store.favoritedBy(Fixtures.BOB, List.of(Fixtures.id(1)))).hasSize(1);
    }

    @Test
    void unfavoritingWhatWasNeverFavoritedIsStillA200WithZero() {
        FavoriteState state = service.unfavorite(Fixtures.id(2), Fixtures.ALICE, false);

        assertThat(state).isEqualTo(new FavoriteState(Fixtures.id(2), false, 0));
    }

    @Test
    void aWallpaperThatDoesNotExistIsA404ForBoth() {
        Throwable favorite = catchThrowable(() -> service.favorite(Fixtures.id(99), Fixtures.ALICE, false));
        Throwable unfavorite = catchThrowable(() -> service.unfavorite(Fixtures.id(99), Fixtures.ALICE, false));

        assertThat(Fixtures.status(favorite)).isEqualTo(404);
        assertThat(Fixtures.code(favorite)).isEqualTo("wallpaper.not-found");
        assertThat(Fixtures.status(unfavorite)).isEqualTo(404);
    }

    @Test
    void aWallpaperThatIsNotPublishedIsA404ForOthersButNotForItsAuthorOrAModerator() {
        Throwable stranger = catchThrowable(() -> service.favorite(Fixtures.id(6), Fixtures.BOB, false));
        FavoriteState own = service.favorite(Fixtures.id(6), Fixtures.ALICE, false);
        FavoriteState moderated = service.favorite(Fixtures.id(7), MODERATOR, true);

        assertThat(Fixtures.status(stranger)).isEqualTo(404);
        assertThat(own.favoriteCount()).isEqualTo(1);
        assertThat(moderated.favorited()).isTrue();
    }

    @Test
    void theFavoritesComeMostRecentFirstAndOnlyTheCallersOwn() {
        service.favorite(Fixtures.id(2), Fixtures.ALICE, false);
        service.favorite(Fixtures.id(1), Fixtures.ALICE, false);
        service.favorite(Fixtures.id(3), Fixtures.ALICE, false);
        service.favorite(Fixtures.id(4), Fixtures.BOB, false);

        FavoritesPage page = service.myFavorites(Fixtures.ALICE, 20, null);

        assertThat(ids(page)).containsExactly(Fixtures.id(3), Fixtures.id(1), Fixtures.id(2));
        assertThat(page.size()).isEqualTo(20);
        assertThat(page.nextCursor()).isNull();
        assertThat(page.items()).allMatch(WallpaperResponse::favoritedByMe);
    }

    @Test
    void aUserWithoutFavoritesGetsAnEmptyPage() {
        FavoritesPage page = service.myFavorites(Fixtures.ALICE, 20, null);

        assertThat(page.items()).isEmpty();
        assertThat(page.nextCursor()).isNull();
    }

    @Test
    void theCursorLeadsFromPageToPageWithoutRepeatingOrSkipping() {
        for (int n = 1; n <= 5; n++) {
            service.favorite(Fixtures.id(n), Fixtures.ALICE, false);
        }

        FavoritesPage first = service.myFavorites(Fixtures.ALICE, 2, null);
        FavoritesPage second = service.myFavorites(Fixtures.ALICE, 2, first.nextCursor());
        FavoritesPage third = service.myFavorites(Fixtures.ALICE, 2, second.nextCursor());

        assertThat(ids(first)).containsExactly(Fixtures.id(5), Fixtures.id(4));
        assertThat(ids(second)).containsExactly(Fixtures.id(3), Fixtures.id(2));
        assertThat(ids(third)).containsExactly(Fixtures.id(1));
        assertThat(third.nextCursor()).isNull();
    }

    @Test
    void aPageThatEndsExactlyAtTheLastFavoriteHasNoNextCursor() {
        service.favorite(Fixtures.id(1), Fixtures.ALICE, false);
        service.favorite(Fixtures.id(2), Fixtures.ALICE, false);

        FavoritesPage page = service.myFavorites(Fixtures.ALICE, 2, null);

        assertThat(page.items()).hasSize(2);
        assertThat(page.nextCursor()).isNull();
    }

    @Test
    void aFavoriteThatIsNotPublishedAnymoreIsLeftOutOfItsPageAndTheCursorStillLeadsOn() {
        for (int n = 1; n <= 4; n++) {
            service.favorite(Fixtures.id(n), Fixtures.ALICE, false);
        }
        store.wallpapers.get(Fixtures.id(4)).put("status", "REMOVED");
        store.wallpapers.remove(Fixtures.id(3));

        FavoritesPage first = service.myFavorites(Fixtures.ALICE, 2, null);
        FavoritesPage second = service.myFavorites(Fixtures.ALICE, 2, first.nextCursor());

        assertThat(first.items()).isEmpty();
        assertThat(first.nextCursor()).isNotNull();
        assertThat(ids(second)).containsExactly(Fixtures.id(2), Fixtures.id(1));
    }

    @Test
    void aCursorOfAnotherUserIsInvalid() {
        service.favorite(Fixtures.id(1), Fixtures.ALICE, false);
        service.favorite(Fixtures.id(2), Fixtures.ALICE, false);
        String alices = service.myFavorites(Fixtures.ALICE, 1, null).nextCursor();

        Throwable failure = catchThrowable(() -> service.myFavorites(Fixtures.BOB, 1, alices));

        assertThat(Fixtures.status(failure)).isEqualTo(400);
        assertThat(Fixtures.code(failure)).isEqualTo("pagination.invalid-cursor");
    }

    @Test
    void aDeletedUserTakesTheFavoritesBackAndTheCountsGoDown() {
        service.favorite(Fixtures.id(1), Fixtures.ALICE, false);
        service.favorite(Fixtures.id(2), Fixtures.ALICE, false);
        service.favorite(Fixtures.id(2), Fixtures.BOB, false);

        service.authorDeleted(Fixtures.ALICE);

        assertThat(count(1)).isZero();
        assertThat(count(2)).isEqualTo(1);
        assertThat(service.myFavorites(Fixtures.ALICE, 20, null).items()).isEmpty();
        FavoritesPage bobs = service.myFavorites(Fixtures.BOB, 20, null);
        assertThat(ids(bobs)).containsExactly(Fixtures.id(2));
    }

    @Test
    void deletingAWallpaperTakesItsFavoritesWithIt() {
        service.favorite(Fixtures.id(6), Fixtures.ALICE, false);

        service.delete(Fixtures.id(6), Fixtures.ALICE, false);

        assertThat(store.favorites).isEmpty();
    }
}
