package dev.wallpaperhub.catalog.collection;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.MongoDatabase;
import dev.wallpaperhub.catalog.wallpaper.MongoSupport;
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

    private MongoDatabase database;
    private MongoCollectionStore store;

    @BeforeEach
    void setUp() {
        database = MongoSupport.freshDatabase();
        store = new MongoCollectionStore(database);
        String alice = CollectionFixtures.ALICE;
        List<String> one = List.of(CollectionFixtures.wallpaper(1));
        store.insert(CollectionFixtures.stored(1, alice, "Beta", 1, one));
        store.insert(CollectionFixtures.stored(2, alice, "Alpha", 2, List.of()));
        store.insert(CollectionFixtures.stored(3, alice, "Gamma", 3, List.of()));
        store.insert(CollectionFixtures.stored(4, CollectionFixtures.BOB, "Bobs", 4, List.of()));
    }

    private List<String> titles(String owner, CollectionSort sort, int page, int size) {
        return store.list(owner, sort, page, size).items().stream()
                .map(d -> d.getString("title"))
                .toList();
    }

    @Test
    void listsTheOwnersCollectionsInEachOrder() {
        String alice = CollectionFixtures.ALICE;
        assertThat(titles(alice, CollectionSort.NEWEST, 0, 20)).containsExactly("Gamma", "Alpha", "Beta");
        assertThat(titles(alice, CollectionSort.OLDEST, 0, 20)).containsExactly("Beta", "Alpha", "Gamma");
        assertThat(titles(alice, CollectionSort.TITLE, 0, 20)).containsExactly("Alpha", "Beta", "Gamma");
        assertThat(store.list(alice, CollectionSort.NEWEST, 0, 20).total()).isEqualTo(3);
    }

    @Test
    void pagesAndTheTotalCountsEverything() {
        assertThat(titles(CollectionFixtures.ALICE, CollectionSort.NEWEST, 0, 2)).containsExactly("Gamma", "Alpha");
        assertThat(titles(CollectionFixtures.ALICE, CollectionSort.NEWEST, 1, 2)).containsExactly("Beta");
        CollectionStore.Slice beyond = store.list(CollectionFixtures.ALICE, CollectionSort.NEWEST, 4, 2);
        assertThat(beyond.items()).isEmpty();
        assertThat(beyond.total()).isEqualTo(3);
    }

    @Test
    void findsByIdWhoeverTheOwnerIs() {
        assertThat(store.find(CollectionFixtures.id(4))).isPresent();
        assertThat(store.find(CollectionFixtures.id(99))).isEmpty();
    }

    @Test
    void replaceSetsUnsetsAndRaisesTheVersion() {
        Document withDescription = CollectionFixtures.stored(5, CollectionFixtures.ALICE, "Old", 5, List.of());
        withDescription.append("description", "To be cleared");
        store.insert(withDescription);
        Date now = new Date();

        Optional<Document> replaced = store.replace(
                CollectionFixtures.id(5),
                CollectionFixtures.ALICE,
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

        assertThat(store.replace(CollectionFixtures.id(1), CollectionFixtures.BOB, null, set, List.of(), new Date()))
                .isEmpty();
        assertThat(store.replace(CollectionFixtures.id(1), CollectionFixtures.ALICE, 3L, set, List.of(), new Date()))
                .isEmpty();
        assertThat(store.replace(CollectionFixtures.id(99), CollectionFixtures.ALICE, null, set, List.of(), new Date()))
                .isEmpty();
        assertThat(store.replace(CollectionFixtures.id(1), CollectionFixtures.ALICE, null, set, List.of(), new Date()))
                .isPresent();
        assertThat(store.find(CollectionFixtures.id(1)).get().getString("title")).isEqualTo("New");
    }

    @Test
    void deleteNeedsTheOwner() {
        assertThat(store.delete(CollectionFixtures.id(1), CollectionFixtures.BOB)).isFalse();
        assertThat(store.delete(CollectionFixtures.id(1), CollectionFixtures.ALICE)).isTrue();
        assertThat(store.delete(CollectionFixtures.id(1), CollectionFixtures.ALICE)).isFalse();
        assertThat(store.find(CollectionFixtures.id(1))).isEmpty();
    }

    @Test
    void deleteAllOfRemovesOnlyThatOwnersCollections() {
        assertThat(store.deleteAllOf(CollectionFixtures.ALICE)).isEqualTo(3);
        assertThat(store.deleteAllOf(CollectionFixtures.ALICE)).isZero();

        assertThat(database.getCollection("collections").countDocuments()).isEqualTo(1);
        assertThat(store.find(CollectionFixtures.id(4))).isPresent();
    }
}
