package dev.wallpaperhub.catalog.collection;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.MongoDatabase;
import dev.wallpaperhub.catalog.wallpaper.MongoSupport;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

/** The store on a real MongoDB with the schema of contracts/db-schema (its validator refuses a document off the contract). */
@EnabledIf("dev.wallpaperhub.catalog.wallpaper.MongoSupport#dockerAvailable")
class MongoCollectionStoreTest {

    private static final String ALICE = CollectionFixtures.ALICE;
    private static final String BOB = CollectionFixtures.BOB;
    private static final String ID1 = CollectionFixtures.id(1);
    private static final String ID4 = CollectionFixtures.id(4);
    private static final String ID5 = CollectionFixtures.id(5);
    private static final String ID99 = CollectionFixtures.id(99);

    private MongoDatabase database;
    private MongoCollectionStore store;

    @BeforeEach
    void setUp() {
        database = MongoSupport.freshDatabase();
        store = new MongoCollectionStore(database);
        List<String> one = List.of(CollectionFixtures.wallpaper(1));
        store.insert(CollectionFixtures.stored(1, ALICE, "Beta", 1, one));
        store.insert(CollectionFixtures.stored(2, ALICE, "Alpha", 2, List.of()));
        store.insert(CollectionFixtures.stored(3, ALICE, "Gamma", 3, List.of()));
        store.insert(CollectionFixtures.stored(4, BOB, "Bobs", 4, List.of()));
    }

    private List<String> titles(String owner, CollectionSort sort, int page, int size) {
        List<String> titles = new ArrayList<>();
        for (Document document : store.list(owner, sort, page, size).items()) {
            titles.add(document.getString("title"));
        }
        return titles;
    }

    @Test
    void listsTheOwnersCollectionsInEachOrder() {
        assertThat(titles(ALICE, CollectionSort.NEWEST, 0, 20)).containsExactly("Gamma", "Alpha", "Beta");
        assertThat(titles(ALICE, CollectionSort.OLDEST, 0, 20)).containsExactly("Beta", "Alpha", "Gamma");
        assertThat(titles(ALICE, CollectionSort.TITLE, 0, 20)).containsExactly("Alpha", "Beta", "Gamma");
        assertThat(store.list(ALICE, CollectionSort.NEWEST, 0, 20).total()).isEqualTo(3);
    }

    @Test
    void pagesAndTheTotalCountsEverything() {
        assertThat(titles(ALICE, CollectionSort.NEWEST, 0, 2)).containsExactly("Gamma", "Alpha");
        assertThat(titles(ALICE, CollectionSort.NEWEST, 1, 2)).containsExactly("Beta");
        CollectionStore.Slice beyond = store.list(ALICE, CollectionSort.NEWEST, 4, 2);
        assertThat(beyond.items()).isEmpty();
        assertThat(beyond.total()).isEqualTo(3);
    }

    @Test
    void findsByIdWhoeverTheOwnerIs() {
        assertThat(store.find(ID4)).isPresent();
        assertThat(store.find(ID99)).isEmpty();
    }

    @Test
    void replaceSetsUnsetsAndRaisesTheVersion() {
        Document withDescription = CollectionFixtures.stored(5, ALICE, "Old", 5, List.of());
        withDescription.append("description", "To be cleared");
        store.insert(withDescription);
        Date now = Date.from(Instant.now());

        Optional<Document> replaced = store.replace(
                ID5,
                ALICE,
                0L,
                new Document("title", "New").append("wallpaperIds", List.of(CollectionFixtures.wallpaper(7))),
                List.of("description"),
                now);

        assertThat(replaced).isPresent();
        Document after = replaced.get();
        assertThat(after.getString("title")).isEqualTo("New");
        assertThat(after.containsKey("description")).isFalse();
        assertThat(after.getList("wallpaperIds", String.class)).containsExactly(CollectionFixtures.wallpaper(7));
        assertThat(((Number) after.get("version")).longValue()).isEqualTo(1);
        assertThat(after.get("updatedAt", Date.class)).isEqualTo(now);
        assertThat(after.get("createdAt", Date.class)).isNotEqualTo(now);
    }

    @Test
    void replaceNeedsTheOwnerAndTheVersion() {
        Document set = new Document("title", "New");

        assertThat(store.replace(ID1, BOB, null, set, List.of(), Date.from(Instant.now())))
                .isEmpty();
        assertThat(store.replace(ID1, ALICE, 3L, set, List.of(), Date.from(Instant.now())))
                .isEmpty();
        assertThat(store.replace(ID99, ALICE, null, set, List.of(), Date.from(Instant.now())))
                .isEmpty();
        assertThat(store.replace(ID1, ALICE, null, set, List.of(), Date.from(Instant.now())))
                .isPresent();
        assertThat(store.find(ID1).get().getString("title")).isEqualTo("New");
    }

    @Test
    void deleteNeedsTheOwner() {
        assertThat(store.delete(ID1, BOB)).isFalse();
        assertThat(store.delete(ID1, ALICE)).isTrue();
        assertThat(store.delete(ID1, ALICE)).isFalse();
        assertThat(store.find(ID1)).isEmpty();
    }

    @Test
    void deleteAllOfRemovesOnlyThatOwnersCollections() {
        assertThat(store.deleteAllOf(ALICE)).isEqualTo(3);
        assertThat(store.deleteAllOf(ALICE)).isZero();

        assertThat(database.getCollection("collections").countDocuments()).isEqualTo(1);
        assertThat(store.find(ID4)).isPresent();
    }
}
