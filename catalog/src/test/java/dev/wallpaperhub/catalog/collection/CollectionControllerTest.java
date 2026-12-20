package dev.wallpaperhub.catalog.collection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.catalog.wallpaper.FakeIdempotency;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import tools.jackson.databind.json.JsonMapper;

/** The HTTP layer of /collections: status codes, headers and the parameters that are refused (the service has its own test). */
class CollectionControllerTest {

    private static final String KEY = "6b0a3f6e-91c4-4f3a-8d2b-0c1f5e7a9d44";

    private FakeCollectionStore store;
    private CollectionController controller;
    private Authentication alice;
    private Authentication bob;

    @BeforeEach
    void setUp() {
        store = new FakeCollectionStore();
        CollectionService service = new CollectionService(store, CollectionFixtures.clock());
        IdempotentCollections creations = new IdempotentCollections(
                service, new FakeIdempotency(), JsonMapper.builder().build());
        controller = new CollectionController(service, creations);
        alice = new UsernamePasswordAuthenticationToken(CollectionFixtures.ALICE, null, List.of());
        bob = new UsernamePasswordAuthenticationToken(CollectionFixtures.BOB, null, List.of());
    }

    private static CollectionRequest request(String title) {
        return new CollectionRequest(title, "About it", List.of(CollectionFixtures.wallpaper(1)));
    }

    private static List<String> fields(Throwable failure) {
        ValidationFailedException e = (ValidationFailedException) failure;
        return e.issues().stream().map(Issue::field).toList();
    }

    @Test
    void createAnswers201WithTheLocationAndTheVersionAsETag() {
        ResponseEntity<CollectionResponse> answer = controller.create(alice, request("Forests"), null);

        assertThat(answer.getStatusCode().value()).isEqualTo(201);
        String id = answer.getBody().id();
        assertThat(answer.getHeaders().getLocation()).hasToString("/api/v1/collections/" + id);
        assertThat(answer.getHeaders().getFirst(HttpHeaders.ETAG)).isEqualTo("\"0\"");
        assertThat(answer.getBody().ownerId()).isEqualTo(CollectionFixtures.ALICE);
    }

    @Test
    void createWithTheSameKeyAndBodyGivesTheFirstCollectionBack() {
        ResponseEntity<CollectionResponse> first = controller.create(alice, request("Forests"), KEY);
        ResponseEntity<CollectionResponse> second = controller.create(alice, request("Forests"), KEY);

        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(store.collections).hasSize(1);
    }

    @Test
    void aKeyThatIsNotAnIdempotencyKeyIsRefused() {
        Throwable failure = catchThrowable(() -> controller.create(alice, request("Forests"), "not a key"));

        assertThat(failure).isInstanceOf(ValidationFailedException.class);
        assertThat(fields(failure)).containsExactly("Idempotency-Key");
        assertThat(store.collections).isEmpty();
    }

    @Test
    void getAnswers200WithTheETagToTheOwnerAnd404ToOthers() {
        String id = controller.create(alice, request("Forests"), null).getBody().id();

        ResponseEntity<CollectionResponse> mine = controller.get(alice, id);
        Throwable theirs = catchThrowable(() -> controller.get(bob, id));

        assertThat(mine.getStatusCode().value()).isEqualTo(200);
        assertThat(mine.getHeaders().getFirst(HttpHeaders.ETAG)).isEqualTo("\"0\"");
        assertThat(CollectionFixtures.status(theirs)).isEqualTo(404);
    }

    @Test
    void replaceWithTheETagFromTheGetWorksOnceAndTheNewETagIsOneHigher() {
        String id = controller.create(alice, request("Forests"), null).getBody().id();

        ResponseEntity<CollectionResponse> replaced = controller.replace(alice, id, "\"0\"", request("Fog"));
        Throwable stale = catchThrowable(() -> controller.replace(alice, id, "\"0\"", request("Mist")));

        assertThat(replaced.getBody().title()).isEqualTo("Fog");
        assertThat(replaced.getHeaders().getFirst(HttpHeaders.ETAG)).isEqualTo("\"1\"");
        assertThat(CollectionFixtures.status(stale)).isEqualTo(409);
        assertThat(CollectionFixtures.code(stale)).isEqualTo("request.version-conflict");
    }

    @Test
    void anIfMatchThatIsNotAVersionNeverMatches() {
        String id = controller.create(alice, request("Forests"), null).getBody().id();

        Throwable failure = catchThrowable(() -> controller.replace(alice, id, "\"abc\"", request("Fog")));

        assertThat(CollectionFixtures.status(failure)).isEqualTo(409);
    }

    @Test
    void replaceWithoutIfMatchApplies() {
        String id = controller.create(alice, request("Forests"), null).getBody().id();

        ResponseEntity<CollectionResponse> replaced = controller.replace(alice, id, null, request("Fog"));

        assertThat(replaced.getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void deleteAnswers204AndThen404() {
        String id = controller.create(alice, request("Forests"), null).getBody().id();

        ResponseEntity<Void> deleted = controller.delete(alice, id);
        Throwable again = catchThrowable(() -> controller.delete(alice, id));

        assertThat(deleted.getStatusCode().value()).isEqualTo(204);
        assertThat(CollectionFixtures.status(again)).isEqualTo(404);
    }

    @Test
    void listsWithTheDefaultsAndOnlyTheCallersCollections() {
        controller.create(alice, request("Forests"), null);
        controller.create(bob, request("Bobs"), null);

        CollectionPageResponse page = controller.list(alice, 0, 20, null);

        assertThat(page.items()).extracting(CollectionResponse::title).containsExactly("Forests");
        assertThat(page.totalItems()).isEqualTo(1);
    }

    @Test
    void aPageSizeAboveTheMaximumIsRefusedNotClamped() {
        Throwable failure = catchThrowable(() -> controller.list(alice, 0, 101, null));

        assertThat(CollectionFixtures.status(failure)).isEqualTo(400);
        assertThat(CollectionFixtures.code(failure)).isEqualTo("pagination.size-too-large");
    }

    @Test
    void namesEveryParameterThatIsWrong() {
        Throwable failure = catchThrowable(() -> controller.list(alice, -1, 0, null));

        assertThat(fields(failure)).containsExactlyInAnyOrder("page", "size");
    }

    @Test
    void aSortThatIsNotAllowedIsRefused() {
        Throwable failure = catchThrowable(() -> controller.list(alice, 0, 20, "favoriteCount,desc"));

        assertThat(CollectionFixtures.status(failure)).isEqualTo(400);
        assertThat(CollectionFixtures.code(failure)).isEqualTo("pagination.sort-not-allowed");
    }

    @Test
    void theThreeSortsAreAccepted() {
        for (String sort : List.of("createdAt,desc", "createdAt,asc", "title,asc")) {
            assertThat(controller.list(alice, 0, 20, sort).items()).isEmpty();
        }
    }

    @Test
    void aSubjectThatIsNotAUserIdOwnsNothing() {
        Authentication nobody = new UsernamePasswordAuthenticationToken("not-a-uuid", null, List.of());

        Throwable failure = catchThrowable(() -> controller.list(nobody, 0, 20, null));

        assertThat(CollectionFixtures.status(failure)).isEqualTo(403);
    }
}
