package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.platform.problem.AppException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

/** The creation with an {@code Idempotency-Key}, with media, account, the store of wallpapers and the store of keys in memory. */
class IdempotentWallpapersTest {

    private static final String KEY = "6b0a3f6e-91c4-4f3a-8d2b-0c1f5e7a9d44";
    private static final String ASSET = Fixtures.asset(50);
    private static final String BOB_ASSET = Fixtures.asset(51);

    private FakeWallpaperStore store;
    private FakeMediaClient media;
    private FakeAuthorLookup authors;
    private FakeIdempotency keys;
    private IdempotentWallpapers creations;

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        media = new FakeMediaClient();
        authors = new FakeAuthorLookup();
        keys = new FakeIdempotency();
        WallpaperEvents events = new FakeWallpaperEvents();
        WallpaperIndexer indexer = new FakeWallpaperIndexer();
        WallpaperService service =
                new WallpaperService(store, media, authors, events, indexer, Fixtures.clock());
        creations = new IdempotentWallpapers(service, keys, JsonMapper.builder().build());
        media.add(FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));
        media.add(FakeMediaClient.ready(BOB_ASSET, Fixtures.BOB, "WALLPAPER"));
    }

    private static CreateWallpaperRequest request(String assetId, String title) {
        return new CreateWallpaperRequest(assetId, title, "A morning", List.of("forest", "fog"), "NATURE");
    }

    private static CreateWallpaperRequest full(String description, List<String> tags, String category) {
        return new CreateWallpaperRequest(ASSET, "One", description, tags, category);
    }

    @Test
    void withoutAKeyNothingIsRemembered() {
        ResponseEntity<WallpaperResponse> answer = creations.create(Fixtures.ALICE, request(ASSET, "One"), null);

        assertThat(answer.getStatusCode().value()).isEqualTo(201);
        assertThat(keys.holds(Fixtures.ALICE, KEY)).isFalse();
        assertThat(store.wallpapers).hasSize(1);
    }

    @Test
    void theSameRequestAgainGetsTheFirstAnswerAndCreatesNothingNew() {
        ResponseEntity<WallpaperResponse> first = creations.create(Fixtures.ALICE, request(ASSET, "One"), KEY);
        ResponseEntity<WallpaperResponse> second = creations.create(Fixtures.ALICE, request(ASSET, "One"), KEY);

        assertThat(second.getStatusCode().value()).isEqualTo(201);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(second.getHeaders().getLocation())
                .isEqualTo(first.getHeaders().getLocation());
        assertThat(second.getHeaders().getFirst(HttpHeaders.ETAG)).isEqualTo("\"1\"");
        assertThat(store.wallpapers).hasSize(1);
        assertThat(media.lookups).isEqualTo(1);
    }

    @Test
    void theSameKeyForAnotherRequestIsRefused() {
        creations.create(Fixtures.ALICE, request(ASSET, "One"), KEY);

        Throwable failure = catchThrowable(() -> creations.create(Fixtures.ALICE, request(ASSET, "Two"), KEY));

        assertThat(Fixtures.status(failure)).isEqualTo(409);
        assertThat(Fixtures.code(failure)).isEqualTo("idempotency.key-reused");
    }

    @Test
    void theKeyOfAnotherUserIsAnotherKey() {
        ResponseEntity<WallpaperResponse> alice = creations.create(Fixtures.ALICE, request(ASSET, "One"), KEY);
        ResponseEntity<WallpaperResponse> bob = creations.create(Fixtures.BOB, request(BOB_ASSET, "One"), KEY);

        assertThat(bob.getBody().id()).isNotEqualTo(alice.getBody().id());
        assertThat(store.wallpapers).hasSize(2);
    }

    @Test
    void aFailedRequestGivesTheKeyBackAndTheRetryCreatesTheWallpaper() {
        authors.failure = AppException.dependencyDown("account");
        Throwable failure = catchThrowable(() -> creations.create(Fixtures.ALICE, request(ASSET, "One"), KEY));
        authors.failure = null;

        ResponseEntity<WallpaperResponse> retry = creations.create(Fixtures.ALICE, request(ASSET, "One"), KEY);

        assertThat(Fixtures.status(failure)).isEqualTo(503);
        assertThat(retry.getStatusCode().value()).isEqualTo(201);
        assertThat(store.wallpapers).hasSize(1);
    }

    @Test
    void whileTheFirstRequestRunsTheSecondIsRefused() {
        keys.claim(Fixtures.ALICE, KEY, IdempotentWallpapers.requestHash(request(ASSET, "One")));

        Throwable failure = catchThrowable(() -> creations.create(Fixtures.ALICE, request(ASSET, "One"), KEY));

        assertThat(Fixtures.status(failure)).isEqualTo(409);
        assertThat(Fixtures.code(failure)).isEqualTo("idempotency.in-progress");
        assertThat(store.wallpapers).isEmpty();
    }

    @Test
    void theHashSeesEveryFieldAndTheOrderOfTheTags() {
        List<String> tags = List.of("forest", "fog");
        CreateWallpaperRequest otherTags = full("A morning", List.of("fog", "forest"), "NATURE");
        CreateWallpaperRequest noDescription = full(null, tags, "NATURE");
        CreateWallpaperRequest otherCategory = full("A morning", tags, "SPACE");

        String hash = IdempotentWallpapers.requestHash(request(ASSET, "One"));

        assertThat(IdempotentWallpapers.requestHash(request(ASSET, "One"))).isEqualTo(hash);
        assertThat(IdempotentWallpapers.requestHash(request(BOB_ASSET, "One"))).isNotEqualTo(hash);
        assertThat(IdempotentWallpapers.requestHash(request(ASSET, "Two"))).isNotEqualTo(hash);
        assertThat(IdempotentWallpapers.requestHash(otherTags)).isNotEqualTo(hash);
        assertThat(IdempotentWallpapers.requestHash(noDescription)).isNotEqualTo(hash);
        assertThat(IdempotentWallpapers.requestHash(otherCategory)).isNotEqualTo(hash);
    }
}
