package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import dev.wallpaperhub.catalog.account.Author;
import dev.wallpaperhub.catalog.media.MediaAsset;
import dev.wallpaperhub.platform.problem.AppException;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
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
    void anAuthorSeesTheirOwnWallpapersInEveryStatusNewestFirstAndPaged() {
        WallpaperStore.Slice all = store.listByAuthor(Fixtures.ALICE, 0, 20);
        WallpaperStore.Slice second = store.listByAuthor(Fixtures.ALICE, 1, 1);
        WallpaperStore.Slice none = store.listByAuthor("00000000-0000-4000-8000-0000000000ff", 0, 20);

        assertThat(ids(all)).containsExactly(Fixtures.id(4), Fixtures.id(1));
        assertThat(all.total()).isEqualTo(2);
        assertThat(ids(second)).containsExactly(Fixtures.id(1));
        assertThat(second.total()).isEqualTo(2);
        assertThat(none.items()).isEmpty();
        assertThat(none.total()).isZero();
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
    void addViewsAddsToTheCountWithoutTouchingTheVersionAndIgnoresWhatIsGone() {
        Document before = stored(1);

        long changed = store.addViews(Map.of(Fixtures.id(1), 5L, Fixtures.id(2), 1L, Fixtures.id(99), 7L));
        store.addViews(Map.of(Fixtures.id(1), 2L));

        assertThat(changed).isEqualTo(2);
        Document after = stored(1);
        assertThat(((Number) after.get("viewCount")).longValue()).isEqualTo(7);
        assertThat(((Number) stored(2).get("viewCount")).longValue()).isEqualTo(1);
        assertThat(((Number) stored(3).get("viewCount")).longValue()).isZero();
        assertThat(after.get("version")).isEqualTo(before.get("version"));
        assertThat(after.get("updatedAt")).isEqualTo(before.get("updatedAt"));
        assertThat(store.addViews(Map.of())).isZero();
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

    private int count(int n) {
        Document found = store.find(Fixtures.id(n)).orElseThrow();
        return found.getInteger("favoriteCount");
    }

    private static Date at(String iso) {
        return Date.from(Instant.parse(iso));
    }

    private static List<String> wallpaperIds(List<WallpaperStore.Favorite> rows) {
        return rows.stream().map(WallpaperStore.Favorite::wallpaperId).toList();
    }

    @Test
    void findsSeveralWallpapersByIdInAnyStatus() {
        List<String> wanted = List.of(Fixtures.id(1), Fixtures.id(4), Fixtures.id(99));

        Map<String, Document> found = store.findAll(wanted);

        assertThat(found).containsOnlyKeys(Fixtures.id(1), Fixtures.id(4));
        assertThat(store.findAll(List.of())).isEmpty();
    }

    @Test
    void aFavoriteIsCountedOnceHoweverOftenItIsAdded() {
        boolean first = store.addFavorite(Fixtures.BOB, Fixtures.id(2), at("2026-11-05T10:00:00Z"));
        boolean again = store.addFavorite(Fixtures.BOB, Fixtures.id(2), at("2026-11-05T11:00:00Z"));
        boolean other = store.addFavorite(Fixtures.ALICE, Fixtures.id(2), at("2026-11-05T12:00:00Z"));

        assertThat(first).isTrue();
        assertThat(again).isFalse();
        assertThat(other).isTrue();
        assertThat(count(2)).isEqualTo(2);
        assertThat(database.getCollection("favorites").countDocuments()).isEqualTo(2);
    }

    @Test
    void favoritingDoesNotChangeTheVersionOfTheWallpaper() {
        Document before = store.find(Fixtures.id(2)).orElseThrow();

        store.addFavorite(Fixtures.BOB, Fixtures.id(2), at("2026-11-05T10:00:00Z"));

        Document after = store.find(Fixtures.id(2)).orElseThrow();
        assertThat(after.getInteger("version")).isEqualTo(before.getInteger("version"));
        assertThat(after.getDate("updatedAt")).isEqualTo(before.getDate("updatedAt"));
    }

    @Test
    void aWallpaperThatIsGoneLeavesNoFavoriteBehind() {
        boolean added = store.addFavorite(Fixtures.BOB, Fixtures.id(99), at("2026-11-05T10:00:00Z"));

        assertThat(added).isFalse();
        assertThat(database.getCollection("favorites").countDocuments()).isZero();
    }

    @Test
    void aRemovedFavoriteLowersTheCountOnceAndNeverBelowZero() {
        store.addFavorite(Fixtures.BOB, Fixtures.id(2), at("2026-11-05T10:00:00Z"));

        boolean first = store.removeFavorite(Fixtures.BOB, Fixtures.id(2));
        boolean again = store.removeFavorite(Fixtures.BOB, Fixtures.id(2));

        assertThat(first).isTrue();
        assertThat(again).isFalse();
        assertThat(count(2)).isZero();
    }

    @Test
    void aCountThatDriftedToZeroStaysAtZero() {
        database.getCollection("favorites")
                .insertOne(new Document("userId", Fixtures.BOB)
                        .append("wallpaperId", Fixtures.id(2))
                        .append("createdAt", at("2026-11-05T10:00:00Z")));

        boolean removed = store.removeFavorite(Fixtures.BOB, Fixtures.id(2));

        assertThat(removed).isTrue();
        assertThat(count(2)).isZero();
    }

    @Test
    void favoritesComeMostRecentFirstAndPageByCursor() {
        store.addFavorite(Fixtures.BOB, Fixtures.id(1), at("2026-11-05T10:00:00Z"));
        store.addFavorite(Fixtures.BOB, Fixtures.id(3), at("2026-11-05T12:00:00Z"));
        store.addFavorite(Fixtures.BOB, Fixtures.id(2), at("2026-11-05T11:00:00Z"));
        store.addFavorite(Fixtures.ALICE, Fixtures.id(2), at("2026-11-05T13:00:00Z"));

        List<WallpaperStore.Favorite> first = store.favoritesOf(Fixtures.BOB, null, 2);
        FavoriteCursor after = FavoriteCursor.of(first.get(1));
        List<WallpaperStore.Favorite> rest = store.favoritesOf(Fixtures.BOB, after, 2);

        assertThat(wallpaperIds(first)).containsExactly(Fixtures.id(3), Fixtures.id(2));
        assertThat(wallpaperIds(rest)).containsExactly(Fixtures.id(1));
    }

    @Test
    void theFavoritesOfAUserAreCountedAsRows() {
        store.addFavorite(Fixtures.BOB, Fixtures.id(1), at("2026-11-05T10:00:00Z"));
        store.addFavorite(Fixtures.BOB, Fixtures.id(2), at("2026-11-05T11:00:00Z"));
        store.addFavorite(Fixtures.ALICE, Fixtures.id(2), at("2026-11-05T13:00:00Z"));

        assertThat(store.countFavorites(Fixtures.BOB)).isEqualTo(2);
        assertThat(store.countFavorites(Fixtures.ALICE)).isEqualTo(1);
        assertThat(store.countFavorites("00000000-0000-4000-8000-0000000000ff")).isZero();
    }

    @Test
    void favoritesWithTheSameTimeAreOrderedByRowAndNoneIsSkippedOrRepeated() {
        Date same = at("2026-11-05T10:00:00Z");
        for (int n = 1; n <= 3; n++) {
            store.addFavorite(Fixtures.BOB, Fixtures.id(n), same);
        }

        List<WallpaperStore.Favorite> first = store.favoritesOf(Fixtures.BOB, null, 1);
        List<WallpaperStore.Favorite> second = store.favoritesOf(Fixtures.BOB, FavoriteCursor.of(first.get(0)), 1);
        List<WallpaperStore.Favorite> third = store.favoritesOf(Fixtures.BOB, FavoriteCursor.of(second.get(0)), 1);
        List<WallpaperStore.Favorite> none = store.favoritesOf(Fixtures.BOB, FavoriteCursor.of(third.get(0)), 1);

        assertThat(wallpaperIds(first)).containsExactly(Fixtures.id(3));
        assertThat(wallpaperIds(second)).containsExactly(Fixtures.id(2));
        assertThat(wallpaperIds(third)).containsExactly(Fixtures.id(1));
        assertThat(none).isEmpty();
    }

    @Test
    void removingTheFavoritesOfAUserLowersTheCountsAndLeavesTheOthersAlone() {
        store.addFavorite(Fixtures.BOB, Fixtures.id(1), at("2026-11-05T10:00:00Z"));
        store.addFavorite(Fixtures.BOB, Fixtures.id(2), at("2026-11-05T11:00:00Z"));
        store.addFavorite(Fixtures.ALICE, Fixtures.id(2), at("2026-11-05T12:00:00Z"));

        long removed = store.removeFavoritesOf(Fixtures.BOB);
        long again = store.removeFavoritesOf(Fixtures.BOB);

        assertThat(removed).isEqualTo(2);
        assertThat(again).isZero();
        assertThat(count(1)).isEqualTo(7);
        assertThat(count(2)).isEqualTo(1);
        assertThat(store.favoritesOf(Fixtures.ALICE, null, 10)).hasSize(1);
        assertThat(store.favoritesOf(Fixtures.BOB, null, 10)).isEmpty();
    }

    @Test
    void theIndexesOfTheContractMakeTheDuplicateImpossible() {
        store.addFavorite(Fixtures.BOB, Fixtures.id(2), at("2026-11-05T10:00:00Z"));

        MongoCollection<Document> rows = database.getCollection("favorites");
        Document duplicate = new Document("userId", Fixtures.BOB)
                .append("wallpaperId", Fixtures.id(2))
                .append("createdAt", at("2026-11-05T11:00:00Z"));

        Throwable failure = catchThrowable(() -> rows.insertOne(duplicate));

        assertThat(failure).isInstanceOf(MongoWriteException.class);
    }

    private static Document decision(String decision, String reason) {
        return new Document("decision", decision)
                .append("reason", reason)
                .append("moderatorId", Fixtures.BOB)
                .append("decidedAt", at("2026-12-10T09:30:00Z"));
    }

    @Test
    void aDecisionSetsStatusAndModerationAndRaisesTheVersion() {
        Document moderation = decision("REMOVED", "a visible watermark");

        Optional<Document> changed = store.moderate(Fixtures.id(1), "REMOVED", moderation, at("2026-12-10T09:30:00Z"));

        Document after = changed.orElseThrow();
        assertThat(after.getString("status")).isEqualTo("REMOVED");
        assertThat(after.getInteger("version")).isEqualTo(2);
        assertThat(after.getDate("updatedAt")).isEqualTo(at("2026-12-10T09:30:00Z"));
        Document stored = store.find(Fixtures.id(1)).orElseThrow();
        assertThat(after.get("moderation", Document.class)).isEqualTo(moderation);
        assertThat(stored).isEqualTo(after);
    }

    @Test
    void aDecisionWithoutAReasonFitsTheSchema() {
        Optional<Document> changed =
                store.moderate(Fixtures.id(1), "REJECTED", decision("REJECTED", null), at("2026-12-10T09:30:00Z"));

        Document after = changed.orElseThrow();
        Document moderation = after.get("moderation", Document.class);
        assertThat(moderation.get("reason")).isNull();
    }

    @Test
    void aDecisionOnAWallpaperThatIsGoneChangesNothing() {
        Optional<Document> changed =
                store.moderate(Fixtures.id(99), "REMOVED", decision("REMOVED", null), at("2026-12-10T09:30:00Z"));

        assertThat(changed).isEmpty();
    }

    @Test
    void aDecisionLeavesTheFavoritesAndTheirCountAlone() {
        store.addFavorite(Fixtures.BOB, Fixtures.id(2), at("2026-11-05T10:00:00Z"));

        store.moderate(Fixtures.id(2), "REMOVED", decision("REMOVED", null), at("2026-12-10T09:30:00Z"));

        assertThat(count(2)).isEqualTo(1);
        assertThat(store.favoritesOf(Fixtures.BOB, null, 10)).hasSize(1);
    }

    private void title(int n, String title) {
        database.getCollection("wallpapers")
                .updateOne(new Document("_id", Fixtures.id(n)), new Document("$set", new Document("title", title)));
    }

    @Test
    void theTextSearchFindsTitleTagsAndDescriptionAndOrdersByScore() {
        title(1, "Misty morning");
        title(3, "Forest light");

        WallpaperStore.Slice slice = store.searchText("forest", ALL, 0, 20);

        // id(3) has the word in the title (weight 10) and in a tag (5), id(1) in a tag only
        assertThat(ids(slice)).containsExactly(Fixtures.id(3), Fixtures.id(1));
        assertThat(slice.total()).isEqualTo(2);
    }

    @Test
    void theTextSearchMatchesAnyWordAndNeverFindsAPendingWallpaper() {
        title(2, "Stars");
        title(4, "Forest stars");

        WallpaperStore.Slice slice = store.searchText("forest stars", ALL, 0, 20);

        assertThat(ids(slice)).containsExactlyInAnyOrder(Fixtures.id(1), Fixtures.id(2), Fixtures.id(3));
        assertThat(store.searchText("nothing", ALL, 0, 20).total()).isZero();
    }

    @Test
    void theTextSearchKeepsTheFiltersAndPages() {
        title(3, "Forest light");
        WallpaperFilter fog = new WallpaperFilter(null, List.of("fog"), null, null, null);
        WallpaperFilter space = new WallpaperFilter("SPACE", null, null, null, null);

        assertThat(ids(store.searchText("forest", fog, 0, 20))).containsExactly(Fixtures.id(1));
        assertThat(store.searchText("forest", space, 0, 20).items()).isEmpty();
        WallpaperStore.Slice second = store.searchText("forest", ALL, 1, 1);
        assertThat(ids(second)).containsExactly(Fixtures.id(1));
        assertThat(second.total()).isEqualTo(2);
        WallpaperStore.Slice beyond = store.searchText("forest", ALL, 5, 1);
        assertThat(beyond.items()).isEmpty();
        assertThat(beyond.total()).isEqualTo(2);
    }

    @Test
    void theTitlePrefixIsTheStartOfEveryWordTypedAndNewestFirst() {
        title(1, "Misty Forest");
        title(2, "Forest Stars");
        title(3, "Deep forest fog");
        title(4, "Forest");

        assertThat(ids(store.searchTitlePrefix("for", ALL, 0, 10)))
                .containsExactly(Fixtures.id(3), Fixtures.id(2), Fixtures.id(1));
        assertThat(ids(store.searchTitlePrefix("FOREST fo", ALL, 0, 10)))
                .containsExactly(Fixtures.id(3), Fixtures.id(2), Fixtures.id(1));
        assertThat(ids(store.searchTitlePrefix("forest fog", ALL, 0, 10))).containsExactly(Fixtures.id(3));
        assertThat(store.searchTitlePrefix("ore", ALL, 0, 10).items()).isEmpty();
    }

    @Test
    void theTitlePrefixTakesRegularExpressionCharactersLiterally() {
        title(1, "Forest (night)");

        assertThat(store.searchTitlePrefix("(night", ALL, 0, 10).total()).isEqualTo(1);
        assertThat(store.searchTitlePrefix("(", ALL, 0, 10).total()).isEqualTo(1);
        assertThat(store.searchTitlePrefix(".*", ALL, 0, 10).total()).isZero();
    }

    @Test
    void theTitlePrefixKeepsTheFiltersAndPages() {
        title(1, "Forest one");
        title(2, "Forest two");
        title(3, "Forest three");
        WallpaperFilter nature = new WallpaperFilter("NATURE", null, null, null, null);

        assertThat(ids(store.searchTitlePrefix("forest", nature, 0, 10)))
                .containsExactly(Fixtures.id(3), Fixtures.id(1));
        WallpaperStore.Slice page = store.searchTitlePrefix("forest", ALL, 1, 2);
        assertThat(ids(page)).containsExactly(Fixtures.id(1));
        assertThat(page.total()).isEqualTo(3);
    }
}
