package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.catalog.media.MediaAsset;
import dev.wallpaperhub.platform.kafka.AvroEvents;
import dev.wallpaperhub.platform.kafka.SchemaById;
import dev.wallpaperhub.platform.kafka.consumer.ConsumedEvents;
import dev.wallpaperhub.platform.kafka.consumer.PermanentException;
import dev.wallpaperhub.platform.kafka.consumer.RetryableException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.avro.Schema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** What catalog does for one media.asset.processed.v1 or media.asset.rejected.v1, with the registry, Redis and the wallpaper service replaced. */
class MediaEventHandlerTest {

    private static final String EVENT = "5c1a0b2e-0000-4000-8000-000000000001";
    private static final String ASSET = Fixtures.asset(4);
    private static final long OCCURRED = 1_796_464_800_000L;
    private static final int PROCESSED_ID = 7;
    private static final int REJECTED_ID = 8;

    private final Schema processedSchema = ContractSchemas.schema(MediaEventHandler.PROCESSED);
    private final Schema rejectedSchema = ContractSchemas.schema(MediaEventHandler.REJECTED);

    private ConsumedEvents consumed;
    private WallpaperService wallpapers;
    private MediaEventHandler handler;

    @BeforeEach
    void setUp() {
        SchemaById schemas = id -> id == PROCESSED_ID ? processedSchema : rejectedSchema;
        consumed = mock(ConsumedEvents.class);
        when(consumed.claim(any())).thenReturn(true);
        wallpapers = mock(WallpaperService.class);
        handler = new MediaEventHandler(schemas, consumed, wallpapers);
    }

    private static Map<String, Object> variant(String kind, int width, int height) {
        Map<String, Object> variant = new LinkedHashMap<>();
        variant.put("kind", kind);
        variant.put("key", "k/" + kind);
        variant.put("url", "http://cdn/a/" + width + ".webp");
        variant.put("width", width);
        variant.put("height", height);
        variant.put("format", "webp");
        variant.put("sizeBytes", 1000L);
        return variant;
    }

    private byte[] processed(String purpose, List<Map<String, Object>> variants) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", EVENT);
        payload.put("assetId", ASSET);
        payload.put("ownerId", Fixtures.ALICE);
        payload.put("purpose", purpose);
        payload.put("width", 1920);
        payload.put("height", 1080);
        payload.put("blurhash", "LEHV6nWB2yk8");
        payload.put("palette", new ArrayList<>(List.of("#2b3a2f", "#aabbcc")));
        payload.put("variants", new ArrayList<>(variants));
        payload.put("occurredAt", OCCURRED);
        return AvroEvents.encode(PROCESSED_ID, processedSchema, payload);
    }

    private byte[] threeVariants(String purpose) {
        return processed(
                purpose,
                List.of(variant("THUMBNAIL", 320, 180), variant("FULL", 1920, 1080), variant("PREVIEW", 960, 540)));
    }

    private byte[] rejected(String purpose) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", EVENT);
        payload.put("assetId", ASSET);
        payload.put("ownerId", Fixtures.ALICE);
        payload.put("purpose", purpose);
        payload.put("reasonCode", "UNSUPPORTED_FORMAT");
        payload.put("occurredAt", OCCURRED);
        return AvroEvents.encode(REJECTED_ID, rejectedSchema, payload);
    }

    @Test
    void aProcessedWallpaperGivesTheServiceTheAssetAsMediaDescribesIt() {
        handler.handle(MediaEventHandler.PROCESSED, threeVariants("WALLPAPER"), null);

        ArgumentCaptor<MediaAsset> captor = ArgumentCaptor.forClass(MediaAsset.class);
        verify(consumed).claim(EVENT);
        verify(wallpapers).mediaProcessed(captor.capture());
        MediaAsset asset = captor.getValue();
        assertThat(asset.id()).isEqualTo(ASSET);
        assertThat(asset.ready()).isTrue();
        assertThat(asset.width()).isEqualTo(1920);
        assertThat(asset.height()).isEqualTo(1080);
        assertThat(asset.blurhash()).isEqualTo("LEHV6nWB2yk8");
        assertThat(asset.palette()).containsExactly("#2b3a2f", "#aabbcc");
        assertThat(asset.variants()).hasSize(3);
        MediaAsset.Variant full = new MediaAsset.Variant("FULL", "http://cdn/a/1920.webp", 1920, 1080);
        assertThat(asset.variants().get(1)).isEqualTo(full);
    }

    @Test
    void aRejectedWallpaperIsRejectedByAssetId() {
        handler.handle(MediaEventHandler.REJECTED, rejected("WALLPAPER"), null);

        verify(wallpapers).mediaRejected(ASSET);
    }

    @Test
    void theEventIdHeaderIsWhatIsClaimedWhenThereIsOne() {
        handler.handle(MediaEventHandler.REJECTED, rejected("WALLPAPER"), "from-the-header");

        verify(consumed).claim("from-the-header");
    }

    @Test
    void anAvatarOrABannerIsNotCatalogsBusiness() {
        handler.handle(MediaEventHandler.PROCESSED, threeVariants("AVATAR"), null);
        handler.handle(MediaEventHandler.REJECTED, rejected("BANNER"), null);

        verifyNoInteractions(wallpapers, consumed);
    }

    @Test
    void aSecondDeliveryIsSkipped() {
        when(consumed.claim(EVENT)).thenReturn(false);

        handler.handle(MediaEventHandler.PROCESSED, threeVariants("WALLPAPER"), null);

        verifyNoInteractions(wallpapers);
    }

    @Test
    void aFailureOfTheServiceGivesTheClaimBackAndIsRetryable() {
        doThrow(new IllegalStateException("the database is down"))
                .when(wallpapers)
                .mediaProcessed(any());

        assertThatThrownBy(() -> handler.handle(MediaEventHandler.PROCESSED, threeVariants("WALLPAPER"), null))
                .isInstanceOf(RetryableException.class);

        verify(consumed).release(EVENT);
    }

    @Test
    void aRedisThatDoesNotAnswerIsRetryableAndNothingIsChanged() {
        when(consumed.claim(any())).thenThrow(new IllegalStateException("redis is down"));

        assertThatThrownBy(() -> handler.handle(MediaEventHandler.REJECTED, rejected("WALLPAPER"), null))
                .isInstanceOf(RetryableException.class);

        verifyNoInteractions(wallpapers);
    }

    @Test
    void aRegistryThatIsDownIsRetryable() {
        SchemaById down = id -> {
            throw new IOException("registry is down");
        };
        handler = new MediaEventHandler(down, consumed, wallpapers);

        assertThatThrownBy(() -> handler.handle(MediaEventHandler.PROCESSED, threeVariants("WALLPAPER"), null))
                .isInstanceOf(RetryableException.class);

        verifyNoInteractions(wallpapers);
    }

    @Test
    void bytesThatAreNotAnEventArePermanentlyWrong() {
        assertThatThrownBy(() -> handler.handle(MediaEventHandler.PROCESSED, new byte[] {1, 2, 3}, null))
                .isInstanceOf(PermanentException.class);
        assertThatThrownBy(() -> handler.handle(MediaEventHandler.PROCESSED, null, null))
                .isInstanceOf(PermanentException.class);
    }

    @Test
    void aProcessedEventWithoutVariantsIsPermanentlyWrongAndNothingIsClaimed() {
        byte[] event = processed("WALLPAPER", List.of());

        assertThatThrownBy(() -> handler.handle(MediaEventHandler.PROCESSED, event, null))
                .isInstanceOf(PermanentException.class);

        verify(consumed, never()).claim(any());
        verifyNoInteractions(wallpapers);
    }

    @Test
    void aTopicThatCatalogDoesNotConsumeIsPermanentlyWrong() {
        assertThatThrownBy(() -> handler.handle("catalog.wallpaper.published.v1", threeVariants("WALLPAPER"), null))
                .isInstanceOf(PermanentException.class);
    }
}
