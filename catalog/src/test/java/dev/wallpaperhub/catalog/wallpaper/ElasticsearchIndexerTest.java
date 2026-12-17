package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.catalog.search.WallpaperIndex.Change;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.stream.IntStream;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the indexer writes for a change, when, and what it does when the index does not take it. */
class ElasticsearchIndexerTest {

    private FakeWallpaperStore store;
    private FakeWallpaperIndex index;
    /** The work that the indexer asked its worker for; a test runs it with {@link #work}. */
    private List<Runnable> queue;

    private ElasticsearchIndexer indexer;

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        index = new FakeWallpaperIndex();
        queue = new ArrayList<>();
        indexer = new ElasticsearchIndexer(store, index, queue::add);
        List<String> tags = List.of("forest", "fog");
        store.add(Fixtures.published(1, "2026-11-01T10:00:00Z", "NATURE", tags, Fixtures.ALICE, 3840));
        store.add(Fixtures.published(2, "2026-11-02T10:00:00Z", "SPACE", tags, Fixtures.BOB, 2560));
        store.add(Fixtures.pending(4, Fixtures.ALICE));
    }

    private void work() {
        while (!queue.isEmpty()) {
            queue.remove(0).run();
        }
    }

    private static List<String> ids(List<Change> changes) {
        return changes.stream().map(Change::id).toList();
    }

    private List<Change> written() {
        return index.requests.stream().flatMap(List::stream).toList();
    }

    @Test
    void nothingIsWrittenBeforeTheWorkerRuns() {
        indexer.changed(Fixtures.id(1));

        assertThat(index.requests).isEmpty();
        assertThat(queue).isNotEmpty();
    }

    @Test
    void aPublishedWallpaperIsWrittenAsItIsNow() {
        indexer.changed(Fixtures.id(1));
        store.wallpapers.get(Fixtures.id(1)).put("title", "Changed after the call");

        work();

        assertThat(index.requests).hasSize(1);
        Change change = index.requests.get(0).get(0);
        assertThat(change.id()).isEqualTo(Fixtures.id(1));
        assertThat(change.document()).containsEntry("title", "Changed after the call");
    }

    @Test
    void severalChangesOfOneWallpaperAreOneWrite() {
        indexer.changed(Fixtures.id(1));
        indexer.changed(Fixtures.id(1));
        indexer.changed(Fixtures.id(2));

        work();

        assertThat(written()).extracting(Change::id).containsExactlyInAnyOrder(Fixtures.id(1), Fixtures.id(2));
        assertThat(index.requests).hasSize(1);
    }

    @Test
    void aWallpaperThatIsNotPublishedOrIsGoneIsTakenOut() {
        store.wallpapers.get(Fixtures.id(2)).put("status", "REMOVED");
        indexer.changed(Fixtures.id(2));
        indexer.changed(Fixtures.id(4));
        indexer.changed(Fixtures.id(9));

        work();

        assertThat(written()).hasSize(3);
        assertThat(written()).allMatch(change -> change.document() == null);
    }

    @Test
    void whenTheIndexIsDownTheChangesStayAndAreWrittenByTheNextFlush() {
        index.down = true;
        indexer.changed(Fixtures.id(1));
        work();
        assertThat(index.requests).isEmpty();

        index.down = false;
        indexer.flush();

        assertThat(written()).extracting(Change::id).containsExactly(Fixtures.id(1));
    }

    @Test
    void aChangeThatTheIndexRefusedIsTriedAgainAndTheOthersAreNot() {
        index.refuse.add(Fixtures.id(2));
        indexer.changed(Fixtures.id(1));
        indexer.changed(Fixtures.id(2));

        work();
        indexer.flush();

        List<String> first = ids(index.requests.get(0));
        List<String> last = ids(index.requests.get(index.requests.size() - 1));
        List<String> all = written().stream().map(Change::id).toList();
        assertThat(first).containsExactlyInAnyOrder(Fixtures.id(1), Fixtures.id(2));
        assertThat(last).containsExactly(Fixtures.id(2));
        assertThat(all).filteredOn(Fixtures.id(1)::equals).hasSize(1);
        assertThat(all).filteredOn(Fixtures.id(2)::equals).hasSize(2);
    }

    @Test
    void aFlushWithoutChangesWritesNothing() {
        indexer.flush();

        assertThat(index.requests).isEmpty();
    }

    @Test
    void aDatabaseThatFailsKeepsTheChangesForTheNextFlush() {
        WallpaperStore flaky = mock(WallpaperStore.class);
        Map<String, Document> found = Map.of(Fixtures.id(1), store.wallpapers.get(Fixtures.id(1)));
        when(flaky.findAll(any()))
                .thenThrow(new IllegalStateException("mongo is away"))
                .thenReturn(found);
        ElasticsearchIndexer withFlakyStore = new ElasticsearchIndexer(flaky, index, queue::add);
        withFlakyStore.changed(Fixtures.id(1));
        work();
        assertThat(index.requests).isEmpty();

        withFlakyStore.flush();

        assertThat(written()).extracting(Change::id).containsExactly(Fixtures.id(1));
    }

    @Test
    void moreThanABatchIsWrittenInSeveralRequests() {
        IntStream.range(0, ElasticsearchIndexer.BATCH + 5).forEach(n -> indexer.changed("wp_gone_" + n));

        work();

        assertThat(index.requests).hasSize(2);
        assertThat(index.requests.get(0)).hasSize(ElasticsearchIndexer.BATCH);
        assertThat(index.requests.get(1)).hasSize(5);
    }

    @Test
    void aRemovedAuthorIsTakenOutOfTheIndexAndTriedAgainWhenThatFails() {
        index.down = true;
        indexer.authorRemoved(Fixtures.ALICE);
        work();
        assertThat(index.authors).isEmpty();

        index.down = false;
        indexer.flush();
        indexer.flush();

        assertThat(index.authors).containsExactly(Fixtures.ALICE);
    }

    @Test
    void aStoppedWorkerIsNotAnError() {
        ElasticsearchIndexer stopped = new ElasticsearchIndexer(store, index, task -> {
            throw new RejectedExecutionException("stopped");
        });

        stopped.changed(Fixtures.id(1));
        stopped.authorRemoved(Fixtures.ALICE);

        assertThat(index.requests).isEmpty();
    }
}
