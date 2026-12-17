package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.catalog.account.Author;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Which changes of a wallpaper are reported to the indexer: the ones that the index shows, once, and only after they happened. */
class WallpaperIndexingTest {

    private static final String MODERATOR = "00000000-0000-4000-8000-000000000009";
    private static final String ID = Fixtures.id(1);

    private FakeWallpaperStore store;
    private FakeWallpaperIndexer indexer;
    private WallpaperService service;

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        indexer = new FakeWallpaperIndexer();
        FakeMediaClient media = new FakeMediaClient();
        FakeWallpaperEvents events = new FakeWallpaperEvents();
        service = new WallpaperService(store, media, new FakeAuthorLookup(), events, indexer, Fixtures.clock());
        List<String> tags = List.of("forest");
        store.add(Fixtures.published(1, "2026-11-01T10:00:00Z", "NATURE", tags, Fixtures.ALICE, 3840));
        store.add(Fixtures.published(2, "2026-11-02T10:00:00Z", "SPACE", tags, Fixtures.BOB, 2560));
        store.add(Fixtures.pending(4, Fixtures.ALICE));
    }

    private static PatchWallpaperRequest patch(String title) {
        PatchWallpaperRequest request = new PatchWallpaperRequest();
        request.setTitle(title);
        return request;
    }

    @Test
    void anEditOfAPublishedWallpaperIsReported() {
        service.patch(ID, Fixtures.ALICE, false, patch("New title"), null);
        ReplaceWallpaperRequest replacement = new ReplaceWallpaperRequest("Newer", null, List.of(), "SPACE");
        service.replace(ID, Fixtures.ALICE, false, replacement, null);

        assertThat(indexer.changed).containsExactly(ID, ID);
    }

    @Test
    void anEditOfAWallpaperThatIsNotPublishedIsNotReported() {
        service.patch(Fixtures.id(4), Fixtures.ALICE, false, patch("New title"), null);

        assertThat(indexer.changed).isEmpty();
    }

    @Test
    void anEditThatFailsIsNotReported() {
        Throwable failure = catchThrowable(() -> service.patch(ID, Fixtures.ALICE, false, patch("New title"), 99L));

        assertThat(Fixtures.status(failure)).isEqualTo(409);
        assertThat(indexer.changed).isEmpty();
    }

    @Test
    void theDeletionOfAPublishedWallpaperIsReportedAndOfAPendingOneIsNot() {
        service.delete(Fixtures.id(4), Fixtures.ALICE, false);
        assertThat(indexer.changed).isEmpty();

        service.delete(ID, Fixtures.ALICE, false);

        assertThat(indexer.changed).containsExactly(ID);
    }

    @Test
    void aDecisionOfAModeratorIsReportedAndTheSameDecisionAgainIsNot() {
        ModerationRequest remove = new ModerationRequest("REMOVED", "no");

        service.moderate(ID, MODERATOR, true, remove);
        service.moderate(ID, MODERATOR, true, remove);

        assertThat(indexer.changed).containsExactly(ID);
    }

    @Test
    void aDecisionThatIsRefusedIsNotReported() {
        Throwable notAModerator =
                catchThrowable(() -> service.moderate(ID, Fixtures.BOB, false, new ModerationRequest("REMOVED", null)));
        Throwable noVariants = catchThrowable(
                () -> service.moderate(Fixtures.id(4), MODERATOR, true, new ModerationRequest("APPROVED", null)));

        assertThat(Fixtures.status(notAModerator)).isEqualTo(403);
        assertThat(Fixtures.status(noVariants)).isEqualTo(409);
        assertThat(indexer.changed).isEmpty();
    }

    @Test
    void aDeletedAuthorIsReportedOnceWithHisId() {
        service.authorDeleted(Fixtures.ALICE);

        assertThat(indexer.authors).containsExactly(Fixtures.ALICE);
    }

    @Test
    void anAuthorWithoutWallpapersIsNotReported() {
        service.authorDeleted("00000000-0000-4000-8000-000000000077");

        assertThat(indexer.authors).isEmpty();
    }

    @Test
    void aNewSnapshotOfAnAuthorChangesNothingInTheIndex() {
        Document before = new Document(store.wallpapers.get(ID));

        service.authorChanged(new Author(Fixtures.ALICE, "alice_w", "Alice W", null));

        assertThat(indexer.changed).isEmpty();
        assertThat(IndexedWallpapers.document(store.wallpapers.get(ID))).isEqualTo(IndexedWallpapers.document(before));
    }
}
