package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;

import dev.wallpaperhub.catalog.account.AuthorLookup;
import dev.wallpaperhub.catalog.search.SearchHits;
import dev.wallpaperhub.catalog.wallpaper.GraphQlPaging.Connection;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * The resolvers against the real services and a store in memory: what they ask for, what they answer and how they page. The schema,
 * the wiring of Spring GraphQL and the HTTP transport are not in these tests (see docs/STATUS.md for how they were checked).
 */
class WallpaperGraphQlControllerTest {

    private FakeWallpaperStore store;
    private FakeWallpaperSearch index;
    private WallpaperGraphQlController controller;
    private Principal alice;
    private Principal bob;
    private Principal moderator;
    private final List<String> viewed = new ArrayList<>();

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        index = new FakeWallpaperSearch();
        WallpaperService service = Fixtures.service(store);
        controller = new WallpaperGraphQlController(
                service,
                new WallpaperSearchService(store, index),
                new GraphQlAuthors(mock(AuthorLookup.class)),
                (wallpaperId, viewer) -> viewed.add(wallpaperId + " by " + viewer));
        alice = new UsernamePasswordAuthenticationToken(
                Fixtures.ALICE, null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
        bob = new UsernamePasswordAuthenticationToken(Fixtures.BOB, null, List.of());
        moderator = new UsernamePasswordAuthenticationToken(
                "00000000-0000-4000-8000-000000000009",
                null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority("ROLE_MODERATOR")));
        for (int n = 1; n <= 5; n++) {
            String day = "2026-11-0" + n + "T10:00:00Z";
            store.add(Fixtures.published(n, day, "NATURE", List.of("forest"), Fixtures.BOB, 3840));
        }
        store.add(Fixtures.pending(6, Fixtures.ALICE));
    }

    private static List<String> ids(Connection connection) {
        return connection.edges().stream().map(edge -> edge.node().id()).toList();
    }

    @Test
    void aPublishedWallpaperIsForEveryone() {
        WallpaperResponse found = controller.wallpaper(Fixtures.id(1), alice);

        assertThat(found.id()).isEqualTo(Fixtures.id(1));
        assertThat(found.favoritedByMe()).isFalse();
    }

    @Test
    void aViewIsCountedForTheReaderWhoIsNotTheAuthorAndOnlyWhenPublished() {
        controller.wallpaper(Fixtures.id(1), alice);
        controller.wallpaper(Fixtures.id(1), bob);
        controller.wallpaper(Fixtures.id(6), alice);
        controller.wallpaper(Fixtures.id(99), alice);

        assertThat(viewed).containsExactly(Fixtures.id(1) + " by " + Fixtures.ALICE);
    }

    @Test
    void aWallpaperThatIsNotPublishedIsOnlyForItsAuthorAndModerators() {
        assertThat(controller.wallpaper(Fixtures.id(6), alice)).isNotNull();
        assertThat(controller.wallpaper(Fixtures.id(6), moderator)).isNotNull();
        assertThat(controller.wallpaper(Fixtures.id(6), bob)).isNull();
    }

    @Test
    void aWallpaperThatDoesNotExistIsNull() {
        assertThat(controller.wallpaper(Fixtures.id(99), alice)).isNull();
    }

    @Test
    void withoutACallerEveryOperationIsUnauthenticated() {
        Throwable failure = catchThrowable(() -> controller.wallpaper(Fixtures.id(1), null));

        assertThat(Fixtures.status(failure)).isEqualTo(401);
    }

    @Test
    void theListingIsPagedForwardByCursor() {
        Connection first = controller.wallpapers(null, 2, null, alice);
        Connection second = controller.wallpapers(null, 2, first.pageInfo().endCursor(), alice);
        Connection third = controller.wallpapers(null, 2, second.pageInfo().endCursor(), alice);

        assertThat(ids(first)).hasSize(2);
        assertThat(ids(second)).hasSize(2);
        assertThat(ids(third)).hasSize(1);
        assertThat(first.pageInfo().hasNextPage()).isTrue();
        assertThat(second.pageInfo().hasNextPage()).isTrue();
        assertThat(third.pageInfo().hasNextPage()).isFalse();
        assertThat(first.totalCount()).isEqualTo(5);
        List<String> all = new ArrayList<>(ids(first));
        all.addAll(ids(second));
        all.addAll(ids(third));
        assertThat(all).doesNotHaveDuplicates().hasSize(5);
    }

    @Test
    void aClientThatChangesFirstBetweenPagesLosesAndRepeatsNothing() {
        Connection two = controller.wallpapers(null, 2, null, alice);

        Connection three = controller.wallpapers(null, 3, two.pageInfo().endCursor(), alice);

        assertThat(ids(three)).containsExactly(Fixtures.id(3), Fixtures.id(4), Fixtures.id(5));
        assertThat(three.pageInfo().hasNextPage()).isFalse();
    }

    @Test
    void theListingDoesNotHaveWhatIsNotPublished() {
        Connection all = controller.wallpapers(null, 100, null, alice);

        assertThat(ids(all)).doesNotContain(Fixtures.id(6));
    }

    @Test
    void firstAndAfterThatAreNotAllowedAreBadUserInput() {
        Throwable zero = catchThrowable(() -> controller.wallpapers(null, 0, null, alice));
        Throwable many = catchThrowable(() -> controller.wallpapers(null, 101, null, alice));
        Throwable cursor = catchThrowable(() -> controller.wallpapers(null, 2, "not-a-cursor", alice));

        assertThat(zero).isInstanceOf(ValidationFailedException.class);
        assertThat(Fixtures.code(many)).isEqualTo("pagination.size-too-large");
        assertThat(Fixtures.code(cursor)).isEqualTo("pagination.invalid-cursor");
    }

    @Test
    void aCursorOfAnotherFilterIsRefused() {
        Connection page = controller.wallpapers(null, 2, null, alice);
        WallpaperFilter other = new WallpaperFilter("SPACE", null, null, null, null);

        Throwable failure = catchThrowable(
                () -> controller.wallpapers(other, 2, page.pageInfo().endCursor(), alice));

        assertThat(Fixtures.code(failure)).isEqualTo("pagination.invalid-cursor");
    }

    @Test
    void aFilterThatIsNotValidIsBadUserInput() {
        WallpaperFilter bad = new WallpaperFilter("FISH", null, null, 0, null);

        Throwable failure = catchThrowable(() -> controller.wallpapers(bad, 2, null, alice));

        ValidationFailedException invalid = (ValidationFailedException) failure;
        assertThat(invalid.issues())
                .extracting(ValidationFailedException.Issue::field)
                .containsExactly("category", "minWidth");
    }

    @Test
    void theSearchAnswersInTheOrderOfTheIndexWithItsFacets() {
        SearchHits.Facet category = new SearchHits.Facet("CATEGORY", List.of(new SearchHits.Bucket("NATURE", 3)));
        index.hits = new SearchHits(List.of(Fixtures.id(3), Fixtures.id(1)), 2, List.of(category));

        SearchResult result = controller.search(" forest ", List.of("CATEGORY", "CATEGORY"), 20, null, alice);

        assertThat(ids(result.wallpapers())).containsExactly(Fixtures.id(3), Fixtures.id(1));
        assertThat(result.wallpapers().totalCount()).isEqualTo(2);
        assertThat(result.facets()).hasSize(1);
        assertThat(result.facets().get(0).key()).isEqualTo("CATEGORY");
        assertThat(index.queries).hasSize(1);
        assertThat(index.queries.get(0).text()).isEqualTo("forest");
        assertThat(index.queries.get(0).facets()).containsExactly("CATEGORY");
        assertThat(index.queries.get(0).autocomplete()).isFalse();
    }

    @Test
    void aSearchCursorWorksOnlyForTheSameQueryAndFacets() {
        index.hits = new SearchHits(List.of(Fixtures.id(3), Fixtures.id(1)), 6, List.of());
        SearchResult page = controller.search("forest", List.of("TAG"), 2, null, alice);
        String after = page.wallpapers().pageInfo().endCursor();

        controller.search("forest", List.of("TAG"), 2, after, alice);
        Throwable otherQuery = catchThrowable(() -> controller.search("space", List.of("TAG"), 2, after, alice));
        Throwable otherFacets = catchThrowable(() -> controller.search("forest", null, 2, after, alice));

        assertThat(index.queries.get(1).page()).isEqualTo(1);
        assertThat(Fixtures.code(otherQuery)).isEqualTo("pagination.invalid-cursor");
        assertThat(Fixtures.code(otherFacets)).isEqualTo("pagination.invalid-cursor");
    }

    @Test
    void aSearchTextThatIsEmptyOrTooLongIsBadUserInput() {
        Throwable blank = catchThrowable(() -> controller.search("  ", null, 20, null, alice));
        Throwable long100 = catchThrowable(() -> controller.search("x".repeat(101), null, 20, null, alice));

        assertThat(blank).isInstanceOf(ValidationFailedException.class);
        assertThat(Fixtures.code(long100)).isEqualTo("search.query-too-long");
    }

    @Test
    void meHasTheIdAndTheRolesWithoutThePrefix() {
        Me me = controller.me(moderator);

        assertThat(me.id()).isEqualTo("00000000-0000-4000-8000-000000000009");
        assertThat(me.roles()).containsExactly("USER", "MODERATOR");
    }

    @Test
    void meListsTheOwnWallpapersInEveryStatus() {
        store.add(Fixtures.published(7, "2026-11-07T10:00:00Z", "SPACE", List.of(), Fixtures.ALICE, 1920));

        Connection own = controller.ownWallpapers(controller.me(alice), 20, null);

        assertThat(ids(own)).containsExactlyInAnyOrder(Fixtures.id(6), Fixtures.id(7));
        assertThat(own.totalCount()).isEqualTo(2);
        assertThat(ids(controller.ownWallpapers(controller.me(bob), 20, null))).hasSize(5);
    }

    @Test
    void favoritingIsIdempotentAndShowsInTheWallpaperAndInMe() {
        WallpaperResponse once = controller.favoriteWallpaper(Fixtures.id(1), alice);
        WallpaperResponse twice = controller.favoriteWallpaper(Fixtures.id(1), alice);

        assertThat(once.favoritedByMe()).isTrue();
        assertThat(once.favoriteCount()).isEqualTo(1);
        assertThat(twice.favoriteCount()).isEqualTo(1);
        Connection favorites = controller.favorites(controller.me(alice), 20, null);
        assertThat(ids(favorites)).containsExactly(Fixtures.id(1));
        assertThat(favorites.totalCount()).isEqualTo(1);

        WallpaperResponse removed = controller.unfavoriteWallpaper(Fixtures.id(1), alice);
        WallpaperResponse again = controller.unfavoriteWallpaper(Fixtures.id(1), alice);

        assertThat(removed.favoritedByMe()).isFalse();
        assertThat(again.favoriteCount()).isZero();
        assertThat(controller.favorites(controller.me(alice), 20, null).edges()).isEmpty();
    }

    @Test
    void aWallpaperThatTheCallerCannotSeeCannotBeFavorited() {
        Throwable failure = catchThrowable(() -> controller.favoriteWallpaper(Fixtures.id(6), bob));

        assertThat(Fixtures.status(failure)).isEqualTo(404);
    }

    @Test
    void theFavoritesArePagedByTheKeysetOfTheRestEndpoint() {
        controller.favoriteWallpaper(Fixtures.id(1), alice);
        controller.favoriteWallpaper(Fixtures.id(2), alice);
        Me me = controller.me(alice);

        Connection first = controller.favorites(me, 1, null);
        Connection second = controller.favorites(me, 1, first.pageInfo().endCursor());

        assertThat(ids(first)).containsExactly(Fixtures.id(2));
        assertThat(first.pageInfo().hasNextPage()).isTrue();
        assertThat(first.totalCount()).isEqualTo(2);
        assertThat(ids(second)).containsExactly(Fixtures.id(1));
        assertThat(second.pageInfo().hasNextPage()).isFalse();
        assertThat(second.pageInfo().endCursor())
                .isEqualTo(second.edges().get(0).cursor());
    }

    @Test
    void theAuthorIsTheLoaderAndTheSnapshotWhenAccountHasNothing() {
        WallpaperResponse wallpaper = controller.wallpaper(Fixtures.id(1), alice);

        Map<WallpaperResponse, AuthorResponse> authors = controller.author(List.of(wallpaper));

        assertThat(authors.get(wallpaper)).isEqualTo(wallpaper.author());
    }
}
