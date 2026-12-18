package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.catalog.media.MediaAsset;
import dev.wallpaperhub.platform.problem.AppException;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The creation of a wallpaper (README 4.1), with media, account and the store in memory. */
class WallpaperCreateTest {

    private static final String ASSET = Fixtures.asset(50);
    private static final String STRANGER = "00000000-0000-4000-8000-000000000003";

    private FakeWallpaperStore store;
    private FakeMediaClient media;
    private FakeAuthorLookup authors;
    private FakeWallpaperEvents events;
    private FakeWallpaperIndexer indexer;
    private WallpaperService service;

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        media = new FakeMediaClient();
        authors = new FakeAuthorLookup();
        events = new FakeWallpaperEvents();
        indexer = new FakeWallpaperIndexer();
        service = new WallpaperService(store, media, authors, events, indexer, Fixtures.clock());
    }

    private static CreateWallpaperRequest request(List<String> tags) {
        return new CreateWallpaperRequest(ASSET, "Misty pines", "A morning", tags, "NATURE");
    }

    private Throwable createFails(CreateWallpaperRequest request) {
        return catchThrowable(() -> service.create(Fixtures.ALICE, request));
    }

    @Test
    void anAssetThatIsReadyGivesAPublishedWallpaperWithTheVariantsOfMedia() {
        media.add(FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));

        WallpaperView view = service.create(Fixtures.ALICE, request(List.of("forest")));

        WallpaperResponse wallpaper = view.wallpaper();
        assertThat(wallpaper.id()).startsWith("wp_").hasSize(29);
        assertThat(wallpaper.status()).isEqualTo("PUBLISHED");
        assertThat(wallpaper.title()).isEqualTo("Misty pines");
        assertThat(wallpaper.tags()).containsExactly("forest");
        assertThat(wallpaper.variants()).hasSize(2);
        assertThat(wallpaper.dimensions().width()).isEqualTo(3840);
        assertThat(wallpaper.author().username()).isEqualTo("alice");
        assertThat(wallpaper.favoritedByMe()).isFalse();
        assertThat(view.version()).isEqualTo(1);
        assertThat(store.wallpapers).containsKey(wallpaper.id());
    }

    @Test
    void anAssetThatIsStillProcessingGivesAWallpaperThatWaitsForMedia() {
        media.add(FakeMediaClient.unfinished(ASSET, Fixtures.ALICE, "PROCESSING"));

        WallpaperView view = service.create(Fixtures.ALICE, request(List.of()));

        assertThat(view.wallpaper().status()).isEqualTo("PENDING_MEDIA");
        assertThat(view.wallpaper().variants()).isEmpty();
        assertThat(view.wallpaper().dimensions()).isNull();
    }

    @Test
    void storesTheDocumentTheCollectionWants() {
        media.add(FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));

        WallpaperView view = service.create(Fixtures.ALICE, request(List.of("forest")));

        Document stored = store.wallpapers.get(view.wallpaper().id());
        assertThat(stored.getString("assetId")).isEqualTo(ASSET);
        assertThat(stored.getInteger("favoriteCount")).isZero();
        assertThat(stored.getInteger("viewCount")).isZero();
        assertThat(stored.getInteger("downloadCount")).isZero();
        assertThat(stored.getDate("createdAt")).isEqualTo(Date.from(Fixtures.NOW));
        assertThat(stored.get("author", Document.class).getString("id")).isEqualTo(Fixtures.ALICE);
    }

    @Test
    void aDescriptionThatWasNotGivenIsNotStored() {
        media.add(FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));
        CreateWallpaperRequest bare = new CreateWallpaperRequest(ASSET, "Misty pines", null, null, "NATURE");

        WallpaperView view = service.create(Fixtures.ALICE, bare);

        assertThat(store.wallpapers.get(view.wallpaper().id())).doesNotContainKey("description");
        assertThat(view.wallpaper().tags()).isEmpty();
    }

    @Test
    void aTagThatIsGivenTwiceIsStoredOnce() {
        media.add(FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));

        WallpaperView view = service.create(Fixtures.ALICE, request(List.of("forest", "fog", "forest")));

        assertThat(view.wallpaper().tags()).containsExactly("forest", "fog");
    }

    @Test
    void moreThanTwentyTagsIsADomainErrorAndMediaIsNotAsked() {
        Throwable failure = createFails(request(Collections.nCopies(21, "tag")));

        assertThat(Fixtures.status(failure)).isEqualTo(400);
        assertThat(Fixtures.code(failure)).isEqualTo("wallpaper.too-many-tags");
        assertThat(((AppException) failure).args()).containsEntry("max", 20);
        assertThat(media.lookups).isZero();
    }

    @Test
    void anAssetThatMediaDoesNotKnowIsA404() {
        Throwable failure = createFails(request(List.of()));

        assertThat(Fixtures.status(failure)).isEqualTo(404);
        assertThat(Fixtures.code(failure)).isEqualTo("media.asset-not-found");
    }

    @Test
    void anAssetOfAnotherUserIsForbiddenAndAccountIsNotAsked() {
        media.add(FakeMediaClient.ready(ASSET, STRANGER, "WALLPAPER"));

        Throwable failure = createFails(request(List.of()));

        assertThat(Fixtures.status(failure)).isEqualTo(403);
        assertThat(Fixtures.code(failure)).isEqualTo("media.asset-not-owned");
        assertThat(authors.lookups).isZero();
        assertThat(store.wallpapers).isEmpty();
    }

    @Test
    void anAssetThatWasUploadedForAnAvatarIsAConflict() {
        media.add(FakeMediaClient.ready(ASSET, Fixtures.ALICE, "AVATAR"));

        Throwable failure = createFails(request(List.of()));

        assertThat(Fixtures.status(failure)).isEqualTo(409);
        assertThat(Fixtures.code(failure)).isEqualTo("media.asset-purpose-mismatch");
    }

    @Test
    void anAssetThatMediaRejectedIsAConflict() {
        media.add(FakeMediaClient.unfinished(ASSET, Fixtures.ALICE, "REJECTED"));

        Throwable failure = createFails(request(List.of()));

        assertThat(Fixtures.status(failure)).isEqualTo(409);
        assertThat(Fixtures.code(failure)).isEqualTo("media.asset-rejected");
    }

    @Test
    void anAssetThatIsReadyButHasNoSizeIsABrokenMedia() {
        media.add(new MediaAsset(ASSET, Fixtures.ALICE, "WALLPAPER", "READY", null, null, null, List.of(), List.of()));

        Throwable failure = createFails(request(List.of()));

        assertThat(Fixtures.status(failure)).isEqualTo(503);
    }

    @Test
    void oneAssetGivesOneWallpaper() {
        media.add(FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));
        service.create(Fixtures.ALICE, request(List.of()));

        Throwable failure = createFails(request(List.of()));

        assertThat(Fixtures.status(failure)).isEqualTo(409);
        assertThat(Fixtures.code(failure)).isEqualTo("wallpaper.asset-already-used");
        assertThat(store.wallpapers).hasSize(1);
    }

    @Test
    void anAccountThatIsDownIsAnUnavailableCatalogAndNothingIsStored() {
        media.add(FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));
        authors.failure = AppException.dependencyDown("account");

        Throwable failure = createFails(request(List.of()));

        assertThat(Fixtures.status(failure)).isEqualTo(503);
        assertThat(store.wallpapers).isEmpty();
    }

    @Test
    void aWallpaperThatIsPublishedAtOnceIsAnnounced() {
        media.add(FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));

        WallpaperView view = service.create(Fixtures.ALICE, request(List.of()));

        assertThat(events.published).containsExactly(view.wallpaper().id());
        assertThat(indexer.changed).containsExactly(view.wallpaper().id());
    }

    @Test
    void aWallpaperThatWaitsForMediaIsNotAnnouncedYet() {
        media.add(FakeMediaClient.unfinished(ASSET, Fixtures.ALICE, "PROCESSING"));

        service.create(Fixtures.ALICE, request(List.of()));

        assertThat(events.published).isEmpty();
        assertThat(indexer.changed).isEmpty();
    }
}
