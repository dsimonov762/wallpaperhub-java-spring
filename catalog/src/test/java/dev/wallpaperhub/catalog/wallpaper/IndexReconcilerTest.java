package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.catalog.search.SearchUnavailableException;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the reconcile reports to the indexer: only what differs, in both directions. */
class IndexReconcilerTest {

    private FakeWallpaperStore store;
    private FakeWallpaperIndex index;
    private FakeWallpaperIndexer indexer;
    private IndexReconciler reconciler;

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        index = new FakeWallpaperIndex();
        indexer = new FakeWallpaperIndexer();
        reconciler = new IndexReconciler(store, index, indexer);
        List<String> tags = List.of("forest", "fog");
        store.add(Fixtures.published(1, "2026-11-01T10:00:00Z", "NATURE", tags, Fixtures.ALICE, 3840));
        store.add(Fixtures.published(2, "2026-11-02T10:00:00Z", "SPACE", tags, Fixtures.BOB, 2560));
        store.add(Fixtures.pending(4, Fixtures.ALICE));
    }

    private void indexAsItShouldBe() {
        for (Document wallpaper : store.wallpapers.values()) {
            if (IndexedWallpapers.indexed(wallpaper)) {
                index.content.put(wallpaper.getString("_id"), IndexedWallpapers.document(wallpaper));
            }
        }
    }

    @Test
    void anIndexThatIsInStepNeedsNothing() {
        indexAsItShouldBe();

        IndexReconciler.Report report = reconciler.run();

        assertThat(report).isEqualTo(new IndexReconciler.Report(2, 0, 0));
        assertThat(indexer.changed).isEmpty();
    }

    @Test
    void anEmptyIndexGetsEveryPublishedWallpaperAndNotThePendingOne() {
        IndexReconciler.Report report = reconciler.run();

        assertThat(report).isEqualTo(new IndexReconciler.Report(2, 2, 0));
        assertThat(indexer.changed).containsExactly(Fixtures.id(1), Fixtures.id(2));
    }

    @Test
    void aDocumentThatIsNotTheCurrentOneIsReported() {
        indexAsItShouldBe();
        index.content.get(Fixtures.id(2)).put("favoriteCount", 41);

        IndexReconciler.Report report = reconciler.run();

        assertThat(report).isEqualTo(new IndexReconciler.Report(2, 1, 0));
        assertThat(indexer.changed).containsExactly(Fixtures.id(2));
    }

    @Test
    void aTitleThatWasEditedInMongoDBIsReported() {
        indexAsItShouldBe();
        store.wallpapers.get(Fixtures.id(1)).put("title", "Edited behind the indexer's back");

        reconciler.run();

        assertThat(indexer.changed).containsExactly(Fixtures.id(1));
    }

    @Test
    void aDocumentWhoseWallpaperIsGoneOrNotPublishedAnymoreIsReported() {
        indexAsItShouldBe();
        index.content.put(Fixtures.id(4), IndexedWallpapers.document(store.wallpapers.get(Fixtures.id(1))));
        index.content.put(Fixtures.id(9), IndexedWallpapers.document(store.wallpapers.get(Fixtures.id(1))));
        store.wallpapers.get(Fixtures.id(2)).put("status", "REMOVED");

        IndexReconciler.Report report = reconciler.run();

        assertThat(report.removed()).isEqualTo(3);
        assertThat(indexer.changed).contains(Fixtures.id(4), Fixtures.id(9), Fixtures.id(2));
    }

    @Test
    void moreThanABatchIsScannedInSeveralPages() {
        for (int n = 5; n <= IndexReconciler.BATCH + 5; n++) {
            store.add(Fixtures.published(n, "2026-11-03T10:00:00Z", "NATURE", List.of("fog"), Fixtures.ALICE, 1920));
        }
        indexAsItShouldBe();
        index.content.remove(Fixtures.id(IndexReconciler.BATCH + 3));

        IndexReconciler.Report report = reconciler.run();

        assertThat(report.scanned()).isEqualTo(IndexReconciler.BATCH + 3);
        assertThat(report.rewritten()).isEqualTo(1);
        assertThat(report.removed()).isZero();
        assertThat(indexer.changed).containsExactly(Fixtures.id(IndexReconciler.BATCH + 3));
    }

    @Test
    void anIndexThatIsDownEndsTheRunWithAnExceptionAndReportsNothing() {
        index.down = true;

        Throwable failure = catchThrowable(() -> reconciler.run());

        assertThat(failure).isInstanceOf(SearchUnavailableException.class);
        assertThat(indexer.changed).isEmpty();
    }
}
