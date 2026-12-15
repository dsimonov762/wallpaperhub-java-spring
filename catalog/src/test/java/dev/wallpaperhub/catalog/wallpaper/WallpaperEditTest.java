package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.ArrayList;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** PUT, PATCH and DELETE of a wallpaper: who may do it, the version check, and what each one changes. */
class WallpaperEditTest {

    private static final String ID = Fixtures.id(1);

    private FakeWallpaperStore store;
    private WallpaperService service;

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        service = Fixtures.service(store);
        List<String> tags = List.of("forest", "fog");
        store.add(Fixtures.published(1, "2026-11-01T10:00:00Z", "NATURE", tags, Fixtures.ALICE, 3840));
        store.add(Fixtures.pending(4, Fixtures.ALICE));
    }

    private static ReplaceWallpaperRequest replacement(String description, List<String> tags) {
        return new ReplaceWallpaperRequest("New title", description, tags, "SPACE");
    }

    private static PatchWallpaperRequest patch(String title) {
        PatchWallpaperRequest request = new PatchWallpaperRequest();
        request.setTitle(title);
        return request;
    }

    private WallpaperView replaceAsAuthor(ReplaceWallpaperRequest request, Long version) {
        return service.replace(ID, Fixtures.ALICE, false, request, version);
    }

    private static void assertProblem(Throwable failure, int status, String code) {
        assertThat(Fixtures.status(failure)).isEqualTo(status);
        assertThat(Fixtures.code(failure)).isEqualTo(code);
    }

    @Test
    void putReplacesTheEditableFieldsAndRaisesTheVersion() {
        WallpaperView view = replaceAsAuthor(replacement("Now with a text", List.of("a", "b")), null);

        WallpaperResponse wallpaper = view.wallpaper();
        assertThat(wallpaper.title()).isEqualTo("New title");
        assertThat(wallpaper.description()).isEqualTo("Now with a text");
        assertThat(wallpaper.tags()).containsExactly("a", "b");
        assertThat(wallpaper.category()).isEqualTo("SPACE");
        assertThat(view.version()).isEqualTo(2);
    }

    @Test
    void putResetsADescriptionAndTagsThatAreLeftOut() {
        WallpaperView view = replaceAsAuthor(replacement(null, null), null);

        assertThat(view.wallpaper().description()).isNull();
        assertThat(view.wallpaper().tags()).isEmpty();
        assertThat(store.wallpapers.get(ID).containsKey("description")).isFalse();
    }

    @Test
    void putCountsATagThatIsGivenTwiceOnce() {
        WallpaperView view = replaceAsAuthor(replacement(null, List.of("a", "a", "b")), null);

        assertThat(view.wallpaper().tags()).containsExactly("a", "b");
    }

    @Test
    void putWithMoreThanTwentyTagsIsRefused() {
        List<String> tags = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            tags.add("tag-" + i);
        }

        Throwable failure = catchThrowable(() -> replaceAsAuthor(replacement(null, tags), null));

        assertThat(Fixtures.code(failure)).isEqualTo("wallpaper.too-many-tags");
        assertThat(store.wallpapers.get(ID).getInteger("version")).isEqualTo(1);
    }

    @Test
    void theVersionInIfMatchDecides() {
        Throwable stale = catchThrowable(() -> replaceAsAuthor(replacement(null, null), 7L));
        WallpaperView current = replaceAsAuthor(replacement(null, null), 1L);

        assertProblem(stale, 409, "request.version-conflict");
        assertThat(current.version()).isEqualTo(2);
        Throwable again = catchThrowable(() -> replaceAsAuthor(replacement(null, null), 1L));
        assertProblem(again, 409, "request.version-conflict");
    }

    @Test
    void anotherUserMayNotChangeAWallpaperHeCanSee() {
        ReplaceWallpaperRequest request = replacement(null, null);

        Throwable failure = catchThrowable(() -> service.replace(ID, Fixtures.BOB, false, request, null));

        assertProblem(failure, 403, "wallpaper.not-owner");
        assertThat(store.wallpapers.get(ID).getString("title")).isEqualTo("Wallpaper 1");
    }

    @Test
    void aWallpaperThatIsNotPublishedDoesNotExistForAnotherUser() {
        Throwable failure = catchThrowable(() -> service.patch(Fixtures.id(4), Fixtures.BOB, false, patch("x"), null));

        assertProblem(failure, 404, "wallpaper.not-found");
    }

    @Test
    void aModeratorMayChangeAnyWallpaper() {
        WallpaperView view = service.replace(Fixtures.id(4), Fixtures.BOB, true, replacement(null, null), null);

        assertThat(view.wallpaper().title()).isEqualTo("New title");
    }

    @Test
    void aWallpaperThatIsNotThereIsNotFound() {
        ReplaceWallpaperRequest request = replacement(null, null);
        String unknown = Fixtures.id(99);

        Throwable failure = catchThrowable(() -> service.replace(unknown, Fixtures.ALICE, false, request, null));

        assertProblem(failure, 404, "wallpaper.not-found");
    }

    @Test
    void patchChangesOnlyTheGivenFields() {
        WallpaperView view = service.patch(ID, Fixtures.ALICE, false, patch("Only the title"), null);

        WallpaperResponse wallpaper = view.wallpaper();
        assertThat(wallpaper.title()).isEqualTo("Only the title");
        assertThat(wallpaper.description()).isEqualTo("About 1");
        assertThat(wallpaper.tags()).containsExactly("forest", "fog");
        assertThat(wallpaper.category()).isEqualTo("NATURE");
        assertThat(view.version()).isEqualTo(2);
    }

    @Test
    void patchWithANullDescriptionClearsIt() {
        PatchWallpaperRequest request = new PatchWallpaperRequest();
        request.setDescription(null);

        WallpaperView view = service.patch(ID, Fixtures.ALICE, false, request, null);

        assertThat(view.wallpaper().description()).isNull();
        assertThat(view.wallpaper().title()).isEqualTo("Wallpaper 1");
    }

    @Test
    void patchWithTagsReplacesThemAndChecksTheirNumber() {
        PatchWallpaperRequest request = new PatchWallpaperRequest();
        request.setTags(List.of("mist"));

        WallpaperView view = service.patch(ID, Fixtures.ALICE, false, request, 1L);

        assertThat(view.wallpaper().tags()).containsExactly("mist");
    }

    @Test
    void patchWithAStaleVersionChangesNothing() {
        Throwable failure = catchThrowable(() -> service.patch(ID, Fixtures.ALICE, false, patch("x"), 3L));

        assertProblem(failure, 409, "request.version-conflict");
        assertThat(store.wallpapers.get(ID).getString("title")).isEqualTo("Wallpaper 1");
    }

    @Test
    void theAuthorDeletesHisWallpaper() {
        service.delete(ID, Fixtures.ALICE, false);

        assertThat(store.wallpapers).doesNotContainKey(ID);
    }

    @Test
    void aStrangerMayNotDeleteAPublishedWallpaper() {
        Throwable failure = catchThrowable(() -> service.delete(ID, Fixtures.BOB, false));

        assertProblem(failure, 403, "wallpaper.not-owner");
        assertThat(store.wallpapers).containsKey(ID);
    }

    @Test
    void aModeratorDeletesAnyWallpaper() {
        service.delete(ID, Fixtures.BOB, true);

        assertThat(store.wallpapers).doesNotContainKey(ID);
    }

    @Test
    void theAuthorCannotDeleteAWallpaperThatAModeratorTookDown() {
        store.wallpapers.get(ID).put("status", "REMOVED");

        Throwable failure = catchThrowable(() -> service.delete(ID, Fixtures.ALICE, false));
        service.delete(ID, Fixtures.BOB, true);

        assertProblem(failure, 409, "wallpaper.removed-by-moderation");
        assertThat(store.wallpapers).doesNotContainKey(ID);
    }

    @Test
    void theAuthorCanDeleteARejectedWallpaperToUseTheAssetAgain() {
        Document rejected = store.wallpapers.get(Fixtures.id(4));
        rejected.put("status", "REJECTED");

        service.delete(Fixtures.id(4), Fixtures.ALICE, false);

        assertThat(store.wallpapers).doesNotContainKey(Fixtures.id(4));
    }

    @Test
    void deletingAWallpaperThatIsNotThereIsNotFound() {
        Throwable failure = catchThrowable(() -> service.delete(Fixtures.id(99), Fixtures.ALICE, false));

        assertProblem(failure, 404, "wallpaper.not-found");
    }
}
