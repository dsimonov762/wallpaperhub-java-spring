package dev.wallpaperhub.catalog.collection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.catalog.wallpaper.FakeIdempotency;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

/** The creation with an {@code Idempotency-Key}, with the store of collections and the store of keys in memory. */
class IdempotentCollectionsTest {

    private static final String KEY = "6b0a3f6e-91c4-4f3a-8d2b-0c1f5e7a9d44";

    private FakeCollectionStore store;
    private IdempotentCollections creations;

    @BeforeEach
    void setUp() {
        store = new FakeCollectionStore();
        CollectionService service = new CollectionService(store, CollectionFixtures.clock());
        creations = new IdempotentCollections(
                service, new FakeIdempotency(), JsonMapper.builder().build());
    }

    private static CollectionRequest request(String title) {
        List<String> ids = List.of(CollectionFixtures.wallpaper(2), CollectionFixtures.wallpaper(1));
        return new CollectionRequest(title, null, ids);
    }

    @Test
    void withoutAKeyNothingIsRemembered() {
        creations.create(CollectionFixtures.ALICE, request("One"), null);
        creations.create(CollectionFixtures.ALICE, request("One"), null);

        assertThat(store.collections).hasSize(2);
    }

    @Test
    void theSameRequestAgainGetsTheFirstAnswerAndCreatesNothingNew() {
        ResponseEntity<CollectionResponse> first = creations.create(CollectionFixtures.ALICE, request("One"), KEY);
        ResponseEntity<CollectionResponse> second = creations.create(CollectionFixtures.ALICE, request("One"), KEY);

        assertThat(second.getStatusCode().value()).isEqualTo(201);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(second.getHeaders().getLocation())
                .isEqualTo(first.getHeaders().getLocation());
        assertThat(second.getHeaders().getFirst(HttpHeaders.ETAG)).isEqualTo("\"0\"");
        assertThat(store.collections).hasSize(1);
    }

    @Test
    void theSameKeyForAnotherRequestIsRefused() {
        creations.create(CollectionFixtures.ALICE, request("One"), KEY);

        Throwable failure = catchThrowable(() -> creations.create(CollectionFixtures.ALICE, request("Two"), KEY));

        assertThat(CollectionFixtures.status(failure)).isEqualTo(409);
        assertThat(CollectionFixtures.code(failure)).isEqualTo("idempotency.key-reused");
        assertThat(store.collections).hasSize(1);
    }

    @Test
    void theOrderOfTheWallpapersIsPartOfTheRequest() {
        creations.create(CollectionFixtures.ALICE, request("One"), KEY);
        List<String> other = List.of(CollectionFixtures.wallpaper(1), CollectionFixtures.wallpaper(2));

        CollectionRequest reordered = new CollectionRequest("One", null, other);

        Throwable failure = catchThrowable(() -> creations.create(CollectionFixtures.ALICE, reordered, KEY));

        assertThat(CollectionFixtures.code(failure)).isEqualTo("idempotency.key-reused");
    }

    @Test
    void theKeyBelongsToTheCaller() {
        ResponseEntity<CollectionResponse> alice = creations.create(CollectionFixtures.ALICE, request("One"), KEY);
        ResponseEntity<CollectionResponse> bob = creations.create(CollectionFixtures.BOB, request("One"), KEY);

        assertThat(bob.getBody().id()).isNotEqualTo(alice.getBody().id());
        assertThat(store.collections).hasSize(2);
    }

    @Test
    void aFailedRequestGivesTheKeyBackAndTheRetryCreatesTheCollection() {
        store.insertFailure = new IllegalStateException("the database is down");
        Throwable failure = catchThrowable(() -> creations.create(CollectionFixtures.ALICE, request("One"), KEY));

        ResponseEntity<CollectionResponse> retry = creations.create(CollectionFixtures.ALICE, request("One"), KEY);

        assertThat(failure).isInstanceOf(IllegalStateException.class);
        assertThat(retry.getStatusCode().value()).isEqualTo(201);
        assertThat(store.collections).hasSize(1);
    }
}
