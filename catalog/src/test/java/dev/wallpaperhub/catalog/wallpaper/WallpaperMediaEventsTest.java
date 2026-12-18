package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.catalog.media.MediaAsset;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The wallpaper of an asset follows media: PENDING_MEDIA to PUBLISHED or REJECTED, once, and never the other way. */
class WallpaperMediaEventsTest {

    private static final String ASSET = Fixtures.asset(50);

    private FakeWallpaperStore store;
    private FakeMediaClient media;
    private FakeWallpaperEvents events;
    private FakeWallpaperIndexer indexer;
    private WallpaperService service;

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        media = new FakeMediaClient();
        events = new FakeWallpaperEvents();
        indexer = new FakeWallpaperIndexer();
        service = new WallpaperService(store, media, new FakeAuthorLookup(), events, indexer, Fixtures.clock());
    }

    private WallpaperResponse createWhileProcessing() {
        media.add(FakeMediaClient.unfinished(ASSET, Fixtures.ALICE, "PROCESSING"));
        CreateWallpaperRequest request = new CreateWallpaperRequest(ASSET, "Misty", null, List.of(), "NATURE");
        return service.create(Fixtures.ALICE, request).wallpaper();
    }

    private Document stored(WallpaperResponse wallpaper) {
        return store.wallpapers.get(wallpaper.id());
    }

    @Test
    void theProcessedEventPublishesAWallpaperThatWasWaiting() {
        WallpaperResponse waiting = createWhileProcessing();
        MediaAsset ready = FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER");

        boolean changed = service.mediaProcessed(ready);

        assertThat(changed).isTrue();
        Document document = stored(waiting);
        assertThat(document.getString("status")).isEqualTo("PUBLISHED");
        assertThat(document.getList("variants", Document.class)).hasSize(2);
        assertThat(document.getInteger("version")).isEqualTo(2);
    }

    @Test
    void theSameEventAgainChangesNothing() {
        WallpaperResponse waiting = createWhileProcessing();
        MediaAsset ready = FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER");
        service.mediaProcessed(ready);

        boolean again = service.mediaProcessed(ready);

        assertThat(again).isFalse();
        assertThat(stored(waiting).getInteger("version")).isEqualTo(2);
    }

    @Test
    void theRejectedEventRejectsAWallpaperThatWasWaitingAndALateProcessedEventDoesNotUndoIt() {
        WallpaperResponse waiting = createWhileProcessing();

        boolean rejected = service.mediaRejected(ASSET);
        boolean late = service.mediaProcessed(FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));

        assertThat(rejected).isTrue();
        assertThat(late).isFalse();
        assertThat(stored(waiting).getString("status")).isEqualTo("REJECTED");
    }

    @Test
    void anEventForAnAssetWithoutAWallpaperChangesNothing() {
        assertThat(service.mediaProcessed(FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER")))
                .isFalse();
        assertThat(service.mediaRejected(ASSET)).isFalse();
    }

    @Test
    void anAssetThatFinishedWhileTheWallpaperWasBeingSavedIsPublishedByTheSecondLook() {
        media.later.put(ASSET, FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));

        WallpaperResponse wallpaper = createWhileProcessing();

        assertThat(wallpaper.status()).isEqualTo("PUBLISHED");
        assertThat(wallpaper.variants()).hasSize(2);
        assertThat(stored(wallpaper).getInteger("version")).isEqualTo(2);
        assertThat(media.lookups).isEqualTo(2);
    }

    @Test
    void anAssetThatWasRejectedWhileTheWallpaperWasBeingSavedIsRejectedByTheSecondLook() {
        media.later.put(ASSET, FakeMediaClient.unfinished(ASSET, Fixtures.ALICE, "REJECTED"));

        WallpaperResponse wallpaper = createWhileProcessing();

        assertThat(wallpaper.status()).isEqualTo("REJECTED");
    }

    @Test
    void aMediaThatDoesNotAnswerTheSecondTimeDoesNotFailTheCreation() {
        media.later.put(ASSET, FakeMediaClient.unfinished(ASSET, Fixtures.ALICE, "PROCESSING"));

        WallpaperResponse wallpaper = createWhileProcessing();

        assertThat(wallpaper.status()).isEqualTo("PENDING_MEDIA");
    }

    @Test
    void anAssetThatIsReadyAtOnceNeedsNoSecondLook() {
        media.add(FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));
        CreateWallpaperRequest request = new CreateWallpaperRequest(ASSET, "Misty", null, List.of(), "NATURE");

        WallpaperResponse wallpaper = service.create(Fixtures.ALICE, request).wallpaper();

        assertThat(wallpaper.status()).isEqualTo("PUBLISHED");
        assertThat(media.lookups).isEqualTo(1);
    }

    @Test
    void theProcessedEventAnnouncesTheWallpaperOnceAndARepeatDoesNot() {
        WallpaperResponse waiting = createWhileProcessing();
        MediaAsset ready = FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER");

        service.mediaProcessed(ready);
        service.mediaProcessed(ready);

        assertThat(events.published).containsExactly(waiting.id());
    }

    @Test
    void aRejectedWallpaperIsNotAnnounced() {
        createWhileProcessing();

        service.mediaRejected(ASSET);
        service.mediaProcessed(FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));

        assertThat(events.published).isEmpty();
    }

    @Test
    void aWallpaperPublishedByTheSecondLookIsAnnounced() {
        media.later.put(ASSET, FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));

        WallpaperResponse wallpaper = createWhileProcessing();

        assertThat(events.published).containsExactly(wallpaper.id());
    }

    @Test
    void aWallpaperRejectedByTheSecondLookIsNotAnnounced() {
        media.later.put(ASSET, FakeMediaClient.unfinished(ASSET, Fixtures.ALICE, "REJECTED"));

        createWhileProcessing();

        assertThat(events.published).isEmpty();
    }

    @Test
    void thePublishedWallpaperIsHandedToTheIndexerOnceAndARejectedOneNever() {
        WallpaperResponse waiting = createWhileProcessing();
        assertThat(indexer.changed).isEmpty();

        service.mediaProcessed(FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));
        service.mediaProcessed(FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));

        assertThat(indexer.changed).containsExactly(waiting.id());
    }

    @Test
    void aRejectedWallpaperIsNotHandedToTheIndexer() {
        createWhileProcessing();

        service.mediaRejected(ASSET);

        assertThat(indexer.changed).isEmpty();
    }

    @Test
    void aWallpaperThatTheSecondLookPublishesIsHandedToTheIndexer() {
        media.later.put(ASSET, FakeMediaClient.ready(ASSET, Fixtures.ALICE, "WALLPAPER"));

        WallpaperResponse wallpaper = createWhileProcessing();

        assertThat(indexer.changed).containsExactly(wallpaper.id());
    }
}
