package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.catalog.search.SearchHits;
import dev.wallpaperhub.catalog.search.SearchQuery;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the search does with the answer of the index, and without it; what the index finds is ElasticsearchSearchTest's. */
class WallpaperSearchServiceTest {

    private FakeWallpaperStore store;
    private FakeWallpaperSearch index;
    private WallpaperSearchService service;

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        index = new FakeWallpaperSearch();
        service = new WallpaperSearchService(store, index);
        store.add(Fixtures.published(1, "2026-11-01T10:00:00Z", "NATURE", List.of("forest"), Fixtures.BOB, 3840));
        store.add(Fixtures.published(2, "2026-11-02T10:00:00Z", "SPACE", List.of("stars"), Fixtures.BOB, 2560));
        store.add(Fixtures.published(3, "2026-11-03T10:00:00Z", "NATURE", List.of("forest"), Fixtures.BOB, 1920));
        store.add(Fixtures.pending(4, Fixtures.BOB));
        store.wallpapers.get(Fixtures.id(1)).put("title", "Misty forest");
        store.wallpapers.get(Fixtures.id(3)).put("title", "Forest at night");
    }

    private static SearchQuery query(String text, int page, int size, List<String> facets) {
        return new SearchQuery(text, false, null, List.of(), facets, page, size);
    }

    private static List<String> ids(SearchPageResponse page) {
        return page.items().stream().map(WallpaperResponse::id).toList();
    }

    @Test
    void theOrderIsTheIndexsAndTheDocumentsAreMongoDBs() {
        index.hits = new SearchHits(List.of(Fixtures.id(3), Fixtures.id(1), Fixtures.id(2)), 3, List.of());

        SearchPageResponse page = service.search(Fixtures.ALICE, query("forest", 0, 20, List.of()));

        assertThat(ids(page)).containsExactly(Fixtures.id(3), Fixtures.id(1), Fixtures.id(2));
        assertThat(page.items().get(0).title()).isEqualTo("Forest at night");
        assertThat(page.totalItems()).isEqualTo(3);
        assertThat(page.page()).isZero();
        assertThat(page.size()).isEqualTo(20);
        assertThat(page.totalPages()).isEqualTo(1);
        assertThat(index.queries).hasSize(1);
    }

    @Test
    void anIdThatIsGonePendingOrNotPublishedAnymoreIsLeftOut() {
        store.wallpapers.get(Fixtures.id(2)).put("status", "REMOVED");
        List<String> ids = List.of(Fixtures.id(1), Fixtures.id(2), Fixtures.id(4), Fixtures.id(9));
        index.hits = new SearchHits(ids, 4, List.of());

        SearchPageResponse page = service.search(Fixtures.ALICE, query("forest", 0, 20, List.of()));

        assertThat(ids(page)).containsExactly(Fixtures.id(1));
        assertThat(page.totalItems()).isEqualTo(4);
    }

    @Test
    void theFacetsOfTheIndexAreAnsweredInTheirOrder() {
        SearchHits.Facet category = new SearchHits.Facet("CATEGORY", List.of(new SearchHits.Bucket("NATURE", 2)));
        SearchHits.Facet tag = new SearchHits.Facet("TAG", List.of());
        index.hits = new SearchHits(List.of(Fixtures.id(1)), 1, List.of(category, tag));

        SearchPageResponse page = service.search(Fixtures.ALICE, query("forest", 0, 20, List.of("CATEGORY", "TAG")));

        assertThat(page.facets()).hasSize(2);
        assertThat(page.facets().get(0).key()).isEqualTo("CATEGORY");
        assertThat(page.facets().get(0).buckets()).containsExactly(new SearchPageResponse.BucketResponse("NATURE", 2));
        assertThat(page.facets().get(1).buckets()).isEmpty();
    }

    @Test
    void theTotalPagesRoundUp() {
        index.hits = new SearchHits(List.of(Fixtures.id(1)), 41, List.of());

        SearchPageResponse page = service.search(Fixtures.ALICE, query("forest", 2, 20, List.of()));

        assertThat(page.totalPages()).isEqualTo(3);
        assertThat(page.page()).isEqualTo(2);
    }

    @Test
    void noHitsIsAnEmptyPageWithoutPages() {
        SearchPageResponse page = service.search(Fixtures.ALICE, query("nothing", 0, 20, List.of()));

        assertThat(page.items()).isEmpty();
        assertThat(page.totalItems()).isZero();
        assertThat(page.totalPages()).isZero();
    }

    @Test
    void theCallersFavoritesAreMarked() {
        store.favorite(Fixtures.ALICE, Fixtures.id(1));
        store.favorite(Fixtures.BOB, Fixtures.id(3));
        index.hits = new SearchHits(List.of(Fixtures.id(1), Fixtures.id(3)), 2, List.of());

        SearchPageResponse page = service.search(Fixtures.ALICE, query("forest", 0, 20, List.of()));

        assertThat(page.items().get(0).favoritedByMe()).isTrue();
        assertThat(page.items().get(1).favoritedByMe()).isFalse();
    }

    @Test
    void withoutTheIndexTheSearchIsAnsweredFromMongoDBAndTheFacetsAreEmpty() {
        index.down = true;

        SearchPageResponse page = service.search(Fixtures.ALICE, query("forest", 0, 20, List.of("TAG", "CATEGORY")));

        assertThat(ids(page)).containsExactlyInAnyOrder(Fixtures.id(1), Fixtures.id(3));
        assertThat(page.totalItems()).isEqualTo(2);
        assertThat(page.facets()).hasSize(2);
        assertThat(page.facets().get(0).key()).isEqualTo("TAG");
        assertThat(page.facets().get(0).buckets()).isEmpty();
        assertThat(page.facets().get(1).key()).isEqualTo("CATEGORY");
    }

    @Test
    void withoutTheIndexNoFacetsAskedForIsNoFacets() {
        index.down = true;

        SearchPageResponse page = service.search(Fixtures.ALICE, query("forest", 0, 20, List.of()));

        assertThat(page.facets()).isEmpty();
    }

    @Test
    void withoutTheIndexTheFiltersStillApplyAndPendingWallpapersAreNeverFound() {
        index.down = true;
        store.wallpapers.get(Fixtures.id(4)).put("title", "Forest pending");
        SearchQuery inSpace = new SearchQuery("forest", false, "SPACE", List.of(), List.of(), 0, 20);

        SearchPageResponse none = service.search(Fixtures.ALICE, inSpace);
        SearchPageResponse nature = service.search(Fixtures.ALICE, query("forest", 0, 20, List.of()));

        assertThat(none.items()).isEmpty();
        assertThat(ids(nature)).doesNotContain(Fixtures.id(4));
    }

    @Test
    void withoutTheIndexTheAutocompleteIsAPrefixOfTheTitle() {
        index.down = true;
        SearchQuery autocomplete = new SearchQuery("for", true, null, List.of(), List.of(), 0, 10);

        SearchPageResponse page = service.search(Fixtures.ALICE, autocomplete);

        assertThat(ids(page)).containsExactlyInAnyOrder(Fixtures.id(1), Fixtures.id(3));
        assertThat(page.size()).isEqualTo(10);
    }

    @Test
    void withoutTheIndexTheFavoritesAreMarkedToo() {
        index.down = true;
        store.favorite(Fixtures.ALICE, Fixtures.id(3));

        SearchPageResponse page = service.search(Fixtures.ALICE, query("forest", 0, 20, List.of()));

        assertThat(page.items().stream()
                        .filter(WallpaperResponse::favoritedByMe)
                        .map(WallpaperResponse::id))
                .containsExactly(Fixtures.id(3));
    }
}
