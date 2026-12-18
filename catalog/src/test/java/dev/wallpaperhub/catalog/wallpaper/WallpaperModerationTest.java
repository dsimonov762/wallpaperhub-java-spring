package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.Date;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The decisions of a moderator on the fake store: what the service does with them, which statuses follow, which events leave. */
class WallpaperModerationTest {

    private static final String MODERATOR = "00000000-0000-4000-8000-000000000009";

    private FakeWallpaperStore store;
    private FakeWallpaperEvents events;
    private FakeWallpaperIndexer indexer;
    private WallpaperService service;

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        events = new FakeWallpaperEvents();
        indexer = new FakeWallpaperIndexer();
        FakeMediaClient media = new FakeMediaClient();
        service = new WallpaperService(store, media, new FakeAuthorLookup(), events, indexer, Fixtures.clock());
        store.add(Fixtures.published(1, "2026-11-01T10:00:00Z", "NATURE", List.of("forest"), Fixtures.ALICE, 1920));
        store.add(Fixtures.pending(2, Fixtures.ALICE));
        Document rejectedByMedia = Fixtures.pending(3, Fixtures.ALICE);
        rejectedByMedia.put("status", "REJECTED");
        store.add(rejectedByMedia);
    }

    private WallpaperView decide(int n, String decision, String reason) {
        return service.moderate(Fixtures.id(n), MODERATOR, true, new ModerationRequest(decision, reason));
    }

    private String status(int n) {
        return store.wallpapers.get(Fixtures.id(n)).getString("status");
    }

    private int favorites(int n) {
        return store.wallpapers.get(Fixtures.id(n)).getInteger("favoriteCount");
    }

    private Document moderation(Document wallpaper) {
        return wallpaper.get("moderation", Document.class);
    }

    private int version(int n) {
        return store.wallpapers.get(Fixtures.id(n)).getInteger("version");
    }

    @Test
    void removingTakesTheWallpaperOutAndRecordsTheDecision() {
        WallpaperView view = decide(1, "REMOVED", "a visible watermark");

        assertThat(view.wallpaper().status()).isEqualTo("REMOVED");
        assertThat(view.version()).isEqualTo(2);
        Document moderation = moderation(store.wallpapers.get(Fixtures.id(1)));
        assertThat(moderation.getString("decision")).isEqualTo("REMOVED");
        assertThat(moderation.getString("reason")).isEqualTo("a visible watermark");
        assertThat(moderation.getString("moderatorId")).isEqualTo(MODERATOR);
        assertThat(moderation.getDate("decidedAt")).isEqualTo(Date.from(Fixtures.NOW));
    }

    @Test
    void rejectingGivesTheStatusRejected() {
        decide(1, "REJECTED", null);

        assertThat(status(1)).isEqualTo("REJECTED");
    }

    @Test
    void aRemovedWallpaperIsGoneForOthersAndStillThereForItsAuthorAndModerators() {
        decide(1, "REMOVED", null);

        Throwable other = catchThrowable(() -> service.get(Fixtures.id(1), Fixtures.BOB, false));
        WallpaperView author = service.get(Fixtures.id(1), Fixtures.ALICE, false);
        WallpaperView moderator = service.get(Fixtures.id(1), MODERATOR, true);

        assertThat(Fixtures.status(other)).isEqualTo(404);
        assertThat(author.wallpaper().status()).isEqualTo("REMOVED");
        assertThat(moderator.wallpaper().status()).isEqualTo("REMOVED");
    }

    @Test
    void approvingBringsARemovedWallpaperBack() {
        decide(1, "REMOVED", "mistake");

        WallpaperView view = decide(1, "APPROVED", null);

        assertThat(view.wallpaper().status()).isEqualTo("PUBLISHED");
        assertThat(view.version()).isEqualTo(3);
        WallpaperView others = service.get(Fixtures.id(1), Fixtures.BOB, false);
        assertThat(others.wallpaper().status()).isEqualTo("PUBLISHED");
    }

    @Test
    void everyChangeIsAnnouncedOnceWithTheDocumentAfterTheDecision() {
        decide(1, "REMOVED", "reason");
        decide(1, "APPROVED", null);

        assertThat(events.moderated).hasSize(2);
        Document first = events.moderated.get(0);
        Document second = events.moderated.get(1);
        assertThat(first.getString("status")).isEqualTo("REMOVED");
        assertThat(first.getInteger("version")).isEqualTo(2);
        assertThat(moderation(first).getString("decision")).isEqualTo("REMOVED");
        assertThat(moderation(second).getString("decision")).isEqualTo("APPROVED");
    }

    @Test
    void theSameDecisionAgainChangesNothingAndTellsNobody() {
        decide(1, "REMOVED", "reason");

        WallpaperView again = decide(1, "REMOVED", "reason");

        assertThat(again.version()).isEqualTo(2);
        assertThat(version(1)).isEqualTo(2);
        assertThat(events.moderated).hasSize(1);
    }

    @Test
    void theSameDecisionWithAnotherReasonIsADecisionOfItsOwn() {
        decide(1, "REMOVED", "reason");

        WallpaperView again = decide(1, "REMOVED", "another reason");

        assertThat(again.version()).isEqualTo(3);
        assertThat(events.moderated).hasSize(2);
    }

    @Test
    void aBlankReasonIsNoReason() {
        decide(1, "REMOVED", "   ");

        Document moderation = moderation(store.wallpapers.get(Fixtures.id(1)));
        assertThat(moderation.getString("reason")).isNull();
    }

    @Test
    void approvingWhatHasNoPicturesYetIsA409AndChangesNothing() {
        Throwable pending = catchThrowable(() -> decide(2, "APPROVED", null));
        Throwable rejected = catchThrowable(() -> decide(3, "APPROVED", null));

        assertThat(Fixtures.status(pending)).isEqualTo(409);
        assertThat(Fixtures.status(rejected)).isEqualTo(409);
        assertThat(status(2)).isEqualTo("PENDING_MEDIA");
        assertThat(version(2)).isEqualTo(1);
        assertThat(events.moderated).isEmpty();
    }

    @Test
    void aWallpaperWithoutPicturesCanStillBeRemovedOrRejected() {
        decide(2, "REMOVED", null);
        decide(3, "REJECTED", null);

        assertThat(status(2)).isEqualTo("REMOVED");
        assertThat(status(3)).isEqualTo("REJECTED");
    }

    @Test
    void onlyModeratorsDecideAndTheRoleIsCheckedBeforeTheWallpaperIsLookedFor() {
        ModerationRequest request = new ModerationRequest("REMOVED", null);

        Throwable user = catchThrowable(() -> service.moderate(Fixtures.id(1), Fixtures.ALICE, false, request));
        Throwable unknownToo = catchThrowable(() -> service.moderate(Fixtures.id(99), Fixtures.ALICE, false, request));

        assertThat(Fixtures.status(user)).isEqualTo(403);
        assertThat(Fixtures.status(unknownToo)).isEqualTo(403);
        assertThat(status(1)).isEqualTo("PUBLISHED");
        assertThat(events.moderated).isEmpty();
    }

    @Test
    void aWallpaperThatDoesNotExistIsA404ForAModerator() {
        Throwable failure = catchThrowable(() -> decide(99, "REMOVED", null));

        assertThat(Fixtures.status(failure)).isEqualTo(404);
        assertThat(Fixtures.code(failure)).isEqualTo("wallpaper.not-found");
    }

    @Test
    void theFavoritesAndTheirCountSurviveARemoval() {
        service.favorite(Fixtures.id(1), Fixtures.BOB, false);

        decide(1, "REMOVED", null);
        decide(1, "APPROVED", null);

        assertThat(favorites(1)).isEqualTo(1);
        assertThat(store.favoritedBy(Fixtures.BOB, List.of(Fixtures.id(1)))).hasSize(1);
    }

    @Test
    void theAuthorCannotDeleteWhatAModeratorRemovedButAModeratorCan() {
        decide(1, "REMOVED", null);

        Throwable author = catchThrowable(() -> service.delete(Fixtures.id(1), Fixtures.ALICE, false));
        service.delete(Fixtures.id(1), MODERATOR, true);

        assertThat(Fixtures.code(author)).isEqualTo("wallpaper.removed-by-moderation");
        assertThat(store.wallpapers).doesNotContainKey(Fixtures.id(1));
    }
}
