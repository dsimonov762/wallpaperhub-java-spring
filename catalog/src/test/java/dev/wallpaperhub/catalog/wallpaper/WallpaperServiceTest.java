package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.platform.problem.AppException;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WallpaperServiceTest {

    private static final WallpaperFilter ALL = new WallpaperFilter(null, null, null, null, null);
    private static final String STRANGER = "00000000-0000-4000-8000-000000000003";

    private FakeWallpaperStore store;
    private WallpaperService service;

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        service = new WallpaperService(store);
        store.add(Fixtures.published(1, "2026-11-01T10:00:00Z", "NATURE", List.of("forest"), Fixtures.ALICE, 3840));
        store.add(Fixtures.published(2, "2026-11-02T10:00:00Z", "SPACE", List.of("stars"), Fixtures.BOB, 2560));
        store.add(Fixtures.pending(3, Fixtures.ALICE));
        store.favorites.add(Fixtures.BOB + "/" + Fixtures.id(1));
    }

    private static void assertNotFound(Throwable failure) {
        assertThat(failure).isInstanceOfSatisfying(AppException.class, e -> {
            assertThat(e.status()).isEqualTo(404);
            assertThat(e.code()).isEqualTo("wallpaper.not-found");
        });
    }

    @Test
    void aPublishedWallpaperIsVisibleToEveryone() {
        WallpaperView view = service.get(Fixtures.id(1), STRANGER, false);

        assertThat(view.wallpaper().id()).isEqualTo(Fixtures.id(1));
        assertThat(view.wallpaper().favoritedByMe()).isFalse();
    }

    @Test
    void favoritedByMeIsAboutTheCaller() {
        assertThat(service.get(Fixtures.id(1), Fixtures.BOB, false).wallpaper().favoritedByMe())
                .isTrue();
    }

    @Test
    void aWallpaperThatIsNotPublishedIsVisibleToItsAuthorAndToModerators() {
        assertThat(service.get(Fixtures.id(3), Fixtures.ALICE, false).wallpaper().status())
                .isEqualTo("PENDING_MEDIA");
        assertThat(service.get(Fixtures.id(3), STRANGER, true).wallpaper().id()).isEqualTo(Fixtures.id(3));
    }

    @Test
    void forEverybodyElseItDoesNotExist() {
        assertNotFound(catchThrowable(() -> service.get(Fixtures.id(3), Fixtures.BOB, false)));
        assertNotFound(catchThrowable(() -> service.get(Fixtures.id(99), Fixtures.BOB, false)));
    }

    @Test
    void aPageCarriesTheTotalsAndWhatTheCallerFavorited() {
        WallpaperPageResponse page = service.list(Fixtures.BOB, ALL, WallpaperSort.NEWEST, 0, 1);

        assertThat(page.items()).hasSize(1);
        assertThat(page.page()).isZero();
        assertThat(page.size()).isEqualTo(1);
        assertThat(page.totalItems()).isEqualTo(2);
        assertThat(page.totalPages()).isEqualTo(2);
        assertThat(page.items().get(0).favoritedByMe()).isTrue();
    }

    @Test
    void anEmptyPageHasNoPages() {
        FakeWallpaperStore empty = new FakeWallpaperStore();

        WallpaperPageResponse page = new WallpaperService(empty).list(Fixtures.BOB, ALL, WallpaperSort.NEWEST, 0, 20);

        assertThat(page.items()).isEmpty();
        assertThat(page.totalItems()).isZero();
        assertThat(page.totalPages()).isZero();
    }

    @Test
    void moreThanTwentyTagsIsADomainError() {
        List<String> tags = Collections.nCopies(21, "tag");
        CreateWallpaperRequest request =
                new CreateWallpaperRequest("ast_" + "0".repeat(26), "Title", null, tags, "NATURE");

        Throwable failure = catchThrowable(() -> service.create(Fixtures.ALICE, request));

        assertThat(failure).isInstanceOfSatisfying(AppException.class, e -> {
            assertThat(e.status()).isEqualTo(400);
            assertThat(e.code()).isEqualTo("wallpaper.too-many-tags");
            assertThat(e.args()).containsEntry("max", 20);
        });
    }

    @Test
    void aValidWallpaperIsNotImplementedYet() {
        CreateWallpaperRequest request =
                new CreateWallpaperRequest("ast_" + "0".repeat(26), "Title", null, List.of("forest"), "NATURE");

        assertThatThrownBy(() -> service.create(Fixtures.ALICE, request))
                .isInstanceOfSatisfying(AppException.class, e -> assertThat(e.status()).isEqualTo(501));
    }
}
