package dev.wallpaperhub.catalog.collection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CollectionServiceTest {

    private FakeCollectionStore store;
    private CollectionService service;

    @BeforeEach
    void setUp() {
        store = new FakeCollectionStore();
        service = new CollectionService(store, CollectionFixtures.clock());
    }

    private static CollectionRequest request(String title, String description, String... wallpapers) {
        List<String> ids = Stream.of(wallpapers)
                .map(Integer::parseInt)
                .map(CollectionFixtures::wallpaper)
                .toList();
        return new CollectionRequest(title, description, ids);
    }

    private CollectionView aliceHasOne() {
        return service.create(CollectionFixtures.ALICE, request("Forests", "Green ones", "1", "2"));
    }

    @Test
    void createsACollectionOfTheCallerAtVersionZero() {
        CollectionView created = aliceHasOne();

        CollectionResponse collection = created.collection();
        assertThat(collection.id()).matches("col_[0-9A-HJKMNP-TV-Z]{26}");
        assertThat(collection.ownerId()).isEqualTo(CollectionFixtures.ALICE);
        assertThat(collection.title()).isEqualTo("Forests");
        assertThat(collection.description()).isEqualTo("Green ones");
        assertThat(collection.wallpaperIds())
                .containsExactly(CollectionFixtures.wallpaper(1), CollectionFixtures.wallpaper(2));
        assertThat(collection.createdAt()).isEqualTo(collection.updatedAt());
        assertThat(created.version()).isZero();
        assertThat(store.collections).containsKey(collection.id());
    }

    @Test
    void aCollectionWithoutDescriptionOrWallpapersIsEmpty() {
        CollectionView created = service.create(CollectionFixtures.ALICE, new CollectionRequest("Empty", null, null));

        assertThat(created.collection().description()).isNull();
        assertThat(created.collection().wallpaperIds()).isEmpty();
        assertThat(store.collections.get(created.collection().id()).containsKey("description"))
                .isFalse();
    }

    @Test
    void theSameWallpaperTwiceIsInTheCollectionOnceAndKeepsItsPlace() {
        String two = CollectionFixtures.wallpaper(2);
        String one = CollectionFixtures.wallpaper(1);

        CollectionView created =
                service.create(CollectionFixtures.ALICE, new CollectionRequest("Twice", null, List.of(two, one, two)));

        assertThat(created.collection().wallpaperIds()).containsExactly(two, one);
    }

    @Test
    void theOwnerReadsItAndEverybodyElseGetsNotFound() {
        String id = aliceHasOne().collection().id();

        assertThat(service.get(id, CollectionFixtures.ALICE).collection().title())
                .isEqualTo("Forests");
        Throwable stranger = catchThrowable(() -> service.get(id, CollectionFixtures.BOB));
        Throwable unknown = catchThrowable(() -> service.get(CollectionFixtures.id(99), CollectionFixtures.ALICE));

        assertThat(CollectionFixtures.status(stranger)).isEqualTo(404);
        assertThat(CollectionFixtures.status(unknown)).isEqualTo(404);
        assertThat(CollectionFixtures.code(stranger)).isEqualTo(CollectionFixtures.code(unknown));
    }

    @Test
    void listsOnlyTheCallersCollectionsInPages() {
        store.add(CollectionFixtures.stored(1, CollectionFixtures.ALICE, "Beta", 1, List.of()));
        store.add(CollectionFixtures.stored(2, CollectionFixtures.ALICE, "Alpha", 2, List.of()));
        store.add(CollectionFixtures.stored(3, CollectionFixtures.ALICE, "Gamma", 3, List.of()));
        store.add(CollectionFixtures.stored(4, CollectionFixtures.BOB, "Bobs", 4, List.of()));

        CollectionPageResponse first = service.list(CollectionFixtures.ALICE, CollectionSort.NEWEST, 0, 2);
        CollectionPageResponse second = service.list(CollectionFixtures.ALICE, CollectionSort.NEWEST, 1, 2);
        CollectionPageResponse byTitle = service.list(CollectionFixtures.ALICE, CollectionSort.TITLE, 0, 20);
        CollectionPageResponse beyond = service.list(CollectionFixtures.ALICE, CollectionSort.NEWEST, 5, 2);

        assertThat(first.items()).extracting(CollectionResponse::title).containsExactly("Gamma", "Alpha");
        assertThat(second.items()).extracting(CollectionResponse::title).containsExactly("Beta");
        assertThat(byTitle.items()).extracting(CollectionResponse::title).containsExactly("Alpha", "Beta", "Gamma");
        assertThat(first.totalItems()).isEqualTo(3);
        assertThat(first.totalPages()).isEqualTo(2);
        assertThat(first.page()).isZero();
        assertThat(first.size()).isEqualTo(2);
        assertThat(beyond.items()).isEmpty();
        assertThat(beyond.totalItems()).isEqualTo(3);
    }

    @Test
    void aUserWithoutCollectionsGetsAnEmptyPage() {
        CollectionPageResponse page = service.list(CollectionFixtures.BOB, CollectionSort.NEWEST, 0, 20);

        assertThat(page.items()).isEmpty();
        assertThat(page.totalItems()).isZero();
        assertThat(page.totalPages()).isZero();
    }

    @Test
    void replaceChangesEverythingAndRaisesTheVersion() {
        String id = aliceHasOne().collection().id();

        CollectionView replaced = service.replace(id, CollectionFixtures.ALICE, request("Fog", null, "3"), 0L);

        assertThat(replaced.version()).isEqualTo(1);
        assertThat(replaced.collection().title()).isEqualTo("Fog");
        assertThat(replaced.collection().description()).isNull();
        assertThat(replaced.collection().wallpaperIds()).containsExactly(CollectionFixtures.wallpaper(3));
        assertThat(replaced.collection().ownerId()).isEqualTo(CollectionFixtures.ALICE);
        assertThat(store.collections.get(id).containsKey("description")).isFalse();
    }

    @Test
    void replaceWithoutAnExpectedVersionAlwaysApplies() {
        String id = aliceHasOne().collection().id();
        service.replace(id, CollectionFixtures.ALICE, request("One", "x"), null);

        CollectionView again = service.replace(id, CollectionFixtures.ALICE, request("Two", "y"), null);

        assertThat(again.version()).isEqualTo(2);
    }

    @Test
    void replaceOfAnotherVersionIsAConflictAndChangesNothing() {
        String id = aliceHasOne().collection().id();

        Throwable failure =
                catchThrowable(() -> service.replace(id, CollectionFixtures.ALICE, request("Fog", null), 5L));

        assertThat(CollectionFixtures.status(failure)).isEqualTo(409);
        assertThat(CollectionFixtures.code(failure)).isEqualTo("request.version-conflict");
        assertThat(store.collections.get(id).getString("title")).isEqualTo("Forests");
    }

    @Test
    void replaceOfAnotherUsersOrAMissingCollectionIsNotFoundWhateverTheVersion() {
        String id = aliceHasOne().collection().id();

        Throwable stranger =
                catchThrowable(() -> service.replace(id, CollectionFixtures.BOB, request("Mine", null), 5L));
        Throwable missing = catchThrowable(
                () -> service.replace(CollectionFixtures.id(99), CollectionFixtures.ALICE, request("X", null), null));

        assertThat(CollectionFixtures.status(stranger)).isEqualTo(404);
        assertThat(CollectionFixtures.status(missing)).isEqualTo(404);
        assertThat(store.collections.get(id).getString("title")).isEqualTo("Forests");
    }

    @Test
    void deleteRemovesTheCollectionOfTheOwnerOnly() {
        String id = aliceHasOne().collection().id();

        Throwable stranger = catchThrowable(() -> service.delete(id, CollectionFixtures.BOB));
        assertThat(CollectionFixtures.status(stranger)).isEqualTo(404);
        assertThat(store.collections).containsKey(id);

        service.delete(id, CollectionFixtures.ALICE);
        Throwable again = catchThrowable(() -> service.delete(id, CollectionFixtures.ALICE));

        assertThat(store.collections).isEmpty();
        assertThat(CollectionFixtures.status(again)).isEqualTo(404);
    }

    @Test
    void whenAUserIsGoneHisCollectionsAreToo() {
        aliceHasOne();
        service.create(CollectionFixtures.ALICE, request("More", null));
        service.create(CollectionFixtures.BOB, request("Bobs", null));

        assertThat(service.ownerDeleted(CollectionFixtures.ALICE)).isEqualTo(2);
        assertThat(service.ownerDeleted(CollectionFixtures.ALICE)).isZero();

        assertThat(store.collections.values())
                .extracting(d -> d.getString("ownerId"))
                .containsExactly(CollectionFixtures.BOB);
    }
}
