package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.catalog.search.SearchQuery;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

/** The checks of the parameters of {@code GET /wallpapers/search} and what is asked of the index. */
class SearchControllerTest {

    private FakeWallpaperSearch index;
    private SearchController controller;
    private Authentication alice;

    @BeforeEach
    void setUp() {
        index = new FakeWallpaperSearch();
        controller = new SearchController(new WallpaperSearchService(new FakeWallpaperStore(), index));
        alice = new UsernamePasswordAuthenticationToken(Fixtures.ALICE, null, List.of());
    }

    private static List<String> fields(Throwable failure) {
        ValidationFailedException e = (ValidationFailedException) failure;
        return e.issues().stream().map(Issue::field).toList();
    }

    private SearchPageResponse search(String q, int size, List<String> facets, boolean autocomplete) {
        return controller.search(alice, q, 0, size, facets, null, null, autocomplete);
    }

    @Test
    void theDefaultsAreTheFirstPageOfTwentyWithoutFacets() {
        SearchPageResponse page = search("forest", 20, null, false);

        assertThat(index.queries).containsExactly(new SearchQuery("forest", false, null, List.of(), List.of(), 0, 20));
        assertThat(page.size()).isEqualTo(20);
        assertThat(page.facets()).isEmpty();
    }

    @Test
    void theTextIsStrippedAndHasAtMostAHundredCharacters() {
        search("  misty pines  ", 20, null, false);
        search("a".repeat(100), 20, null, false);

        assertThat(index.queries.get(0).text()).isEqualTo("misty pines");
        assertThat(index.queries.get(1).text()).hasSize(100);
    }

    @Test
    void aTextOfMoreThanAHundredCharactersIsRefusedWithItsOwnCode() {
        Throwable failure = catchThrowable(() -> search("a".repeat(101), 20, null, false));

        assertThat(Fixtures.status(failure)).isEqualTo(400);
        assertThat(Fixtures.code(failure)).isEqualTo("search.query-too-long");
        assertThat(index.queries).isEmpty();
    }

    @Test
    void aBlankTextIsNamed() {
        Throwable failure = catchThrowable(() -> search("   ", 20, null, false));

        assertThat(fields(failure)).containsExactly("q");
    }

    @Test
    void aSizeAboveTheMaximumIsRefusedNotClamped() {
        Throwable failure = catchThrowable(() -> search("forest", 101, null, false));

        assertThat(Fixtures.status(failure)).isEqualTo(400);
        assertThat(Fixtures.code(failure)).isEqualTo("pagination.size-too-large");
    }

    @Test
    void everythingThatIsWrongIsNamedAtOnce() {
        List<String> tags = List.of("Bad Tag");

        Throwable failure =
                catchThrowable(() -> controller.search(alice, "forest", -1, 0, List.of("COLOR"), "ART", tags, false));

        assertThat(fields(failure)).containsExactlyInAnyOrder("page", "size", "facets", "category", "tag");
    }

    @Test
    void moreThanTwentyTagsAreRefused() {
        List<String> tags = IntStream.range(0, 21).mapToObj(n -> "tag-" + n).toList();

        Throwable failure = catchThrowable(() -> controller.search(alice, "forest", 0, 20, null, null, tags, false));

        assertThat(fields(failure)).containsExactly("tag");
    }

    @Test
    void theFacetsAndTheTagsAreAskedOnceEachInTheOrderOfTheRequest() {
        List<String> facets = List.of("TAG", "CATEGORY", "TAG");
        List<String> tags = List.of("forest", "fog", "forest");

        controller.search(alice, "forest", 1, 10, facets, "NATURE", tags, false);

        SearchQuery asked = index.queries.get(0);
        assertThat(asked.facets()).containsExactly("TAG", "CATEGORY");
        assertThat(asked.tags()).containsExactly("forest", "fog");
        assertThat(asked.category()).isEqualTo("NATURE");
        assertThat(asked.page()).isEqualTo(1);
        assertThat(asked.size()).isEqualTo(10);
    }

    @Test
    void theAutocompleteHasNoFacetsHoweverManyAreAskedFor() {
        SearchPageResponse page = search("mis", 10, List.of("CATEGORY"), true);

        assertThat(index.queries.get(0).autocomplete()).isTrue();
        assertThat(index.queries.get(0).facets()).isEmpty();
        assertThat(page.facets()).isEmpty();
    }
}
