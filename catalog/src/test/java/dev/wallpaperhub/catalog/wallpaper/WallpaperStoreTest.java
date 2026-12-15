package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.mongodb.client.MongoDatabase;
import dev.wallpaperhub.catalog.account.Author;
import dev.wallpaperhub.catalog.media.MediaAsset;
import dev.wallpaperhub.platform.problem.AppException;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

/** The read side on a real MongoDB with the collections of contracts/db-schema (the tests insert documents, they never define a schema). */
@EnabledIf("dev.wallpaperhub.catalog.wallpaper.MongoSupport#dockerAvailable")
class WallpaperStoreTest {

    private static final WallpaperFilter ALL = new WallpaperFilter(null, null, null, null, null);

    private MongoDatabase database;
    private MongoWallpaperStore store;

    @BeforeEach
    void setUp() {
        database = MongoSupport.freshDatabase();
        store = new MongoWallpaperStore(database);
        List<String> forestAndFog = List.of("forest", "fog");
        Document first = Fixtures.published(1, "2026-11-01T10:00:00Z", "NATURE", forestAndFog, Fixtures.ALICE, 3840);
        Document second = Fixtures.published(2, "2026-11-02T10:00:00Z", "SPACE", List.of("stars"), Fixtures.BOB, 2560);
        Document third = Fixtures.published(3, "2026-11-03T10:00:00Z", "NATURE", List.of("forest"), Fixtures.BOB, 1920);
        Document pending = Fixtures.pending(4, Fixtures.ALICE);
        database.getCollection("wallpapers").insertMany(List.of(first, second, third, pending));
        database.getCollection("wallpapers")
                .updateOne(new Document("_id", Fixtures.id(1)), new Document("$set", new Document("favoriteCount", 7)));
    }

    private static List<String> ids(WallpaperStore.Slice slice) {
        return slice.items().stream().map(d -> d.getString("_id")).toList();
    }

    private List<String> newest(WallpaperFilter filter) {
        return ids(store.list(filter, WallpaperSort.NEWEST, 0, 20));
    }

    @Test
    void listsOnlyPublishedWallpapersNewestFirst() {
        WallpaperStore.Slice slice = store.list(ALL, WallpaperSort.NEWEST, 0, 20);

        assertThat(ids(slice)).containsExactly(Fixtures.id(3), Fixtures.id(2), Fixtures.id(1));
        assertThat(slice.total()).isEqualTo(3);
    }

    @Test
    void pagesAndKeepsTheTotal() {
        WallpaperStore.Slice second = store.list(ALL, WallpaperSort.NEWEST, 1, 2);
        WallpaperStore.Slice beyond = store.list(ALL, WallpaperSort.NEWEST, 5, 2);

        assertThat(ids(second)).containsExactly(Fixtures.id(1));
        assertThat(second.total()).isEqualTo(3);
        assertThat(beyond.items()).isEmpty();
        assertThat(beyond.total()).isEqualTo(3);
    }

    @Test
    void sortsOldestFirstAndByFavorites() {
        assertThat(ids(store.list(ALL, WallpaperSort.OLDEST, 0, 20)))
                .containsExactly(Fixtures.id(1), Fixtures.id(2), Fixtures.id(3));
        assertThat(ids(store.list(ALL, WallpaperSort.MOST_FAVORITED, 0, 20)))
                .containsExactly(Fixtures.id(1), Fixtures.id(3), Fixtures.id(2));
    }

    @Test
    void filtersByCategoryTagsAuthorAndSize() {
        WallpaperFilter nature = new WallpaperFilter("NATURE", null, null, null, null);
        WallpaperFilter forestAndFog = new WallpaperFilter(null, List.of("forest", "fog"), null, null, null);
        WallpaperFilter bob = new WallpaperFilter(null, null, Fixtures.BOB, null, null);
        WallpaperFilter wide = new WallpaperFilter(null, null, null, 2000, 1000);

        assertThat(newest(nature)).containsExactly(Fixtures.id(3), Fixtures.id(1));
        assertThat(newest(forestAndFog)).containsExactly(Fixtures.id(1));
        assertThat(newest(bob)).containsExactly(Fixtures.id(3), Fixtures.id(2));
        assertThat(newest(wide)).containsExactly(Fixtures.id(2), Fixtures.id(1));
    }

    @Test
    void findsAWallpaperOfAnyStatusById() {
        assertThat(store.find(Fixtures.id(4))).isPresent();
        assertThat(store.find(Fixtures.id(99))).isEmpty();
    }

    @Test
    void knowsWhichWallpapersAUserFavorited() {
        database.getCollection("favorites")
                .insertOne(new Document("userId", Fixtures.ALICE)
                        .append("wallpaperId", Fixtures.id(2))
                        .append("createdAt", Date.from(Instant.parse("2026-11-04T10:00:00Z"))));

        Set<String> alice = store.favoritedBy(Fixtures.ALICE, List.of(Fixtures.id(1), Fixtures.id(2)));
        Set<String> bob = store.favoritedBy(Fixtures.BOB, List.of(Fixtures.id(1), Fixtures.id(2)));

        assertThat(alice).containsExactly(Fixtures.id(2));
        assertThat(bob).isEmpty();
        assertThat(store.favoritedBy(Fixtures.ALICE, List.of())).isEmpty();
    }

    private static Document created(int n, MediaAsset asset) {
        String assetId = asset.id();
        List<String> tags = List.of("fog");
        CreateWallpaperRequest request = new CreateWallpaperRequest(assetId, "New " + n, null, tags, "NATURE");
        Author author = new Author(Fixtures.ALICE, "alice", "Alice A.", null);
        return WallpaperDocuments.create(Fixtures.id(n), request, tags, asset, author, Fixtures.NOW);
    }

    @Test
    void theCollectionAcceptsAPublishedAndAPendingWallpaperAsTheServiceCreatesThem() {
        MediaAsset ready = FakeMediaClient.ready(Fixtures.asset(10), Fixtures.ALICE, "WALLPAPER");
        MediaAsset processing = FakeMediaClient.unfinished(Fixtures.asset(11), Fixtures.ALICE, "PROCESSING");

        store.insert(created(10, ready));
        store.insert(created(11, processing));

        assertThat(store.find(Fixtures.id(10)).orElseThrow().getString("status"))
                .isEqualTo("PUBLISHED");
        assertThat(store.find(Fixtures.id(11)).orElseThrow().getString("status"))
                .isEqualTo("PENDING_MEDIA");
    }

    @Test
    void aSecondWallpaperForTheSameAssetIsAConflict() {
        MediaAsset ready = FakeMediaClient.ready(Fixtures.asset(1), Fixtures.ALICE, "WALLPAPER");

        Throwable failure = catchThrowable(() -> store.insert(created(20, ready)));

        assertThat(Fixtures.status(failure)).isEqualTo(409);
        assertThat(((AppException) failure).code()).isEqualTo("wallpaper.asset-already-used");
        assertThat(store.find(Fixtures.id(20))).isEmpty();
    }

    private Document stored(int n) {
        return store.find(Fixtures.id(n)).orElseThrow();
    }

    @Test
    void aPendingWallpaperBecomesPublishedWithTheFieldsOfTheAsset() {
        MediaAsset ready = FakeMediaClient.ready(Fixtures.asset(4), Fixtures.ALICE, "WALLPAPER");
        Date now = Date.from(Fixtures.NOW);

        Optional<Document> changed = store.publishPending(Fixtures.asset(4), ready, now);

        Document document = changed.orElseThrow();
        assertThat(document.getString("status")).isEqualTo("PUBLISHED");
        assertThat(document.getList("variants", Document.class)).hasSize(2);
        assertThat(document.get("dimensions", Document.class).getInteger("width"))
                .isEqualTo(3840);
        assertThat(document.getString("blurhash")).isEqualTo(ready.blurhash());
        assertThat(document.getInteger("version")).isEqualTo(2);
        assertThat(document.getDate("updatedAt")).isEqualTo(now);
        assertThat(stored(4).getString("status")).isEqualTo("PUBLISHED");
        assertThat(newest(ALL)).contains(Fixtures.id(4));
    }

    @Test
    void aSecondEventForTheSameAssetChangesNothing() {
        MediaAsset ready = FakeMediaClient.ready(Fixtures.asset(4), Fixtures.ALICE, "WALLPAPER");
        store.publishPending(Fixtures.asset(4), ready, Date.from(Fixtures.NOW));

        Optional<Document> again = store.publishPending(Fixtures.asset(4), ready, Date.from(Fixtures.NOW));

        assertThat(again).isEmpty();
        assertThat(stored(4).getInteger("version")).isEqualTo(2);
    }

    @Test
    void aWallpaperThatIsNotPendingIsLeftAsItIs() {
        MediaAsset ready = FakeMediaClient.ready(Fixtures.asset(1), Fixtures.ALICE, "WALLPAPER");

        Optional<Document> published = store.publishPending(Fixtures.asset(1), ready, Date.from(Fixtures.NOW));
        Optional<Document> rejected = store.rejectPending(Fixtures.asset(1), Date.from(Fixtures.NOW));

        assertThat(published).isEmpty();
        assertThat(rejected).isEmpty();
        assertThat(stored(1).getInteger("version")).isEqualTo(1);
    }

    @Test
    void anAssetWithoutAWallpaperChangesNothing() {
        MediaAsset ready = FakeMediaClient.ready(Fixtures.asset(99), Fixtures.ALICE, "WALLPAPER");

        assertThat(store.publishPending(Fixtures.asset(99), ready, Date.from(Fixtures.NOW)))
                .isEmpty();
        assertThat(store.rejectPending(Fixtures.asset(99), Date.from(Fixtures.NOW)))
                .isEmpty();
    }

    @Test
    void aPendingWallpaperWhoseAssetWasRejectedIsRejectedAndNotListed() {
        Optional<Document> changed = store.rejectPending(Fixtures.asset(4), Date.from(Fixtures.NOW));

        assertThat(changed.orElseThrow().getString("status")).isEqualTo("REJECTED");
        assertThat(stored(4).getInteger("version")).isEqualTo(2);
        assertThat(newest(ALL)).doesNotContain(Fixtures.id(4));
    }

    @Test
    void refreshAuthorChangesTheSnapshotOfAllTheWallpapersOfTheAuthorAndNothingElse() {
        Document before = stored(1);

        long changed = store.refreshAuthor(new Author(Fixtures.ALICE, "alice_w", "Alice W", null));

        assertThat(changed).isEqualTo(2);
        for (int n : new int[] {1, 4}) {
            Document author = stored(n).get("author", Document.class);
            assertThat(author.getString("username")).isEqualTo("alice_w");
            assertThat(author.getString("displayName")).isEqualTo("Alice W");
            assertThat(author.get("avatarUrl")).isNull();
        }
        Document after = stored(1);
        assertThat(after.get("version")).isEqualTo(before.get("version"));
        assertThat(after.get("updatedAt")).isEqualTo(before.get("updatedAt"));
        assertThat(stored(2).get("author", Document.class).getString("username"))
                .isEqualTo("bob");
    }

    @Test
    void refreshAuthorTwiceChangesNothingTheSecondTime() {
        Author author = new Author(Fixtures.ALICE, "alice_w", "Alice W", "http://localhost:9000/a.webp");
        store.refreshAuthor(author);

        assertThat(store.refreshAuthor(author)).isZero();
        assertThat(stored(1).get("author", Document.class).getString("avatarUrl"))
                .isEqualTo(author.avatarUrl());
    }

    @Test
    void refreshAuthorOfAUserWithoutWallpapersChangesNothing() {
        Author nobody = new Author("00000000-0000-4000-8000-0000000000ff", "nobody", "Nobody", null);

        assertThat(store.refreshAuthor(nobody)).isZero();
    }

    @Test
    void removeAllOfTakesTheWallpapersOfTheAuthorOutOfTheReads() {
        Document before = stored(1);

        long changed = store.removeAllOf(Fixtures.ALICE, Date.from(Fixtures.NOW));

        assertThat(changed).isEqualTo(2);
        assertThat(stored(1).getString("status")).isEqualTo("REMOVED");
        assertThat(stored(4).getString("status")).isEqualTo("REMOVED");
        assertThat(stored(1).getInteger("version")).isEqualTo(before.getInteger("version") + 1);
        assertThat(stored(2).getString("status")).isEqualTo("PUBLISHED");
        assertThat(newest(ALL)).containsExactly(Fixtures.id(3), Fixtures.id(2));
    }

    @Test
    void removeAllOfTwiceChangesNothingTheSecondTime() {
        store.removeAllOf(Fixtures.ALICE, Date.from(Fixtures.NOW));

        assertThat(store.removeAllOf(Fixtures.ALICE, Date.from(Fixtures.NOW))).isZero();
        assertThat(stored(1).getInteger("version")).isEqualTo(2);
    }

    @Test
    void updateChangesAndRemovesFieldsAndRaisesTheVersion() {
        Date now = Date.from(Fixtures.NOW);
        Document set = new Document("title", "New");
        set.append("tags", List.of("a"));

        Document changed = store.update(Fixtures.id(1), null, set, List.of("description"), now)
                .orElseThrow();

        assertThat(changed.getString("title")).isEqualTo("New");
        assertThat(changed.getList("tags", String.class)).containsExactly("a");
        assertThat(changed.containsKey("description")).isFalse();
        assertThat(changed.getInteger("version")).isEqualTo(2);
        assertThat(changed.get("updatedAt")).isEqualTo(now);
        assertThat(stored(1).getString("title")).isEqualTo("New");
    }

    @Test
    void updateWithTheCurrentVersionWorksAndWithAnotherOneChangesNothing() {
        Date now = Date.from(Fixtures.NOW);
        Document set = new Document("title", "New");

        Optional<Document> stale = store.update(Fixtures.id(1), 5L, set, List.of(), now);
        Optional<Document> current = store.update(Fixtures.id(1), 1L, set, List.of(), now);
        Optional<Document> again = store.update(Fixtures.id(1), 1L, set, List.of(), now);

        assertThat(stale).isEmpty();
        assertThat(current).isPresent();
        assertThat(again).isEmpty();
        assertThat(stored(1).getInteger("version")).isEqualTo(2);
    }

    @Test
    void updateOfAnUnknownWallpaperChangesNothing() {
        Document set = new Document("title", "New");

        Optional<Document> changed = store.update(Fixtures.id(99), null, set, List.of(), Date.from(Fixtures.NOW));

        assertThat(changed).isEmpty();
    }

    @Test
    void deleteRemovesTheWallpaperAndItsFavoritesAndFreesTheAsset() {
        database.getCollection("favorites")
                .insertOne(new Document("userId", Fixtures.BOB)
                        .append("wallpaperId", Fixtures.id(1))
                        .append("createdAt", Date.from(Fixtures.NOW)));

        boolean deleted = store.delete(Fixtures.id(1));

        assertThat(deleted).isTrue();
        assertThat(store.find(Fixtures.id(1))).isEmpty();
        assertThat(store.favoritedBy(Fixtures.BOB, List.of(Fixtures.id(1)))).isEmpty();
        Document again = Fixtures.published(1, "2026-12-01T10:00:00Z", "NATURE", List.of(), Fixtures.ALICE, 1920);
        again.put("_id", Fixtures.id(9));
        store.insert(again);
        assertThat(store.find(Fixtures.id(9))).isPresent();
    }

    @Test
    void deleteOfAWallpaperThatIsNotThereIsFalse() {
        assertThat(store.delete(Fixtures.id(99))).isFalse();
    }
}
