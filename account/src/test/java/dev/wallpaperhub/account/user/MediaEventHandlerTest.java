package dev.wallpaperhub.account.user;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.account.outbox.ContractSchemas;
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
import java.util.UUID;
import org.apache.avro.Schema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What account does for one media.asset.processed.v1 or media.asset.rejected.v1, with the registry, Redis and the user service replaced. */
class MediaEventHandlerTest {

    private static final String EVENT = "5c1a0b2e-0000-4000-8000-000000000001";
    private static final String ASSET = "ast_01HXZ3Q8K5N2V7B9C4D6F8G0JM";
    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final long OCCURRED = 1_796_464_800_000L;
    private static final int PROCESSED_ID = 7;
    private static final int REJECTED_ID = 8;

    private final Schema processedSchema = ContractSchemas.schema(MediaEventHandler.PROCESSED);
    private final Schema rejectedSchema = ContractSchemas.schema(MediaEventHandler.REJECTED);

    private ConsumedEvents consumed;
    private UserService users;
    private MediaEventHandler handler;

    @BeforeEach
    void setUp() {
        SchemaById schemas = id -> id == PROCESSED_ID ? processedSchema : rejectedSchema;
        consumed = mock(ConsumedEvents.class);
        when(consumed.claim(any())).thenReturn(true);
        users = mock(UserService.class);
        handler = new MediaEventHandler(schemas, consumed, users);
    }

    private static Map<String, Object> variant(String kind, String url, int width, int height) {
        Map<String, Object> variant = new LinkedHashMap<>();
        variant.put("kind", kind);
        variant.put("key", "k/" + kind);
        variant.put("url", url);
        variant.put("width", width);
        variant.put("height", height);
        variant.put("format", "webp");
        variant.put("sizeBytes", 1000L);
        return variant;
    }

    private byte[] processed(String purpose, String ownerId, List<Map<String, Object>> variants) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", EVENT);
        payload.put("assetId", ASSET);
        payload.put("ownerId", ownerId);
        payload.put("purpose", purpose);
        payload.put("width", 1920);
        payload.put("height", 1080);
        payload.put("blurhash", "LEHV6nWB2yk8");
        payload.put("variants", new ArrayList<>(variants));
        payload.put("occurredAt", OCCURRED);
        return AvroEvents.encode(PROCESSED_ID, processedSchema, payload);
    }

    private byte[] threeVariants(String purpose) {
        return processed(
                purpose,
                OWNER.toString(),
                List.of(
                        variant("THUMBNAIL", "http://cdn/a/320.webp", 320, 180),
                        variant("FULL", "http://cdn/a/1920.webp", 1920, 1080),
                        variant("PREVIEW", "http://cdn/a/960.webp", 960, 540)));
    }

    private byte[] rejected(String purpose) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", EVENT);
        payload.put("assetId", ASSET);
        payload.put("ownerId", OWNER.toString());
        payload.put("purpose", purpose);
        payload.put("reasonCode", "UNSUPPORTED_FORMAT");
        payload.put("occurredAt", OCCURRED);
        return AvroEvents.encode(REJECTED_ID, rejectedSchema, payload);
    }

    @Test
    void aProcessedAvatarGivesTheUrlOfItsLargestVariant() {
        handler.handle(MediaEventHandler.PROCESSED, threeVariants("AVATAR"), null);

        verify(consumed).claim(EVENT);
        verify(users).imageProcessed(OWNER, ImageKind.AVATAR, ASSET, "http://cdn/a/1920.webp");
    }

    @Test
    void aProcessedBannerIsForTheBanner() {
        handler.handle(MediaEventHandler.PROCESSED, threeVariants("BANNER"), null);

        verify(users).imageProcessed(OWNER, ImageKind.BANNER, ASSET, "http://cdn/a/1920.webp");
    }

    @Test
    void aRejectedAvatarUnlinksIt() {
        handler.handle(MediaEventHandler.REJECTED, rejected("AVATAR"), null);

        verify(users).imageRejected(OWNER, ImageKind.AVATAR, ASSET);
    }

    @Test
    void theEventIdHeaderIsWhatIsClaimedWhenThereIsOne() {
        handler.handle(MediaEventHandler.REJECTED, rejected("AVATAR"), "from-the-header");

        verify(consumed).claim("from-the-header");
    }

    @Test
    void aWallpaperIsNotAccountsBusiness() {
        handler.handle(MediaEventHandler.PROCESSED, threeVariants("WALLPAPER"), null);
        handler.handle(MediaEventHandler.REJECTED, rejected("WALLPAPER"), null);

        verifyNoInteractions(users, consumed);
    }

    @Test
    void aSecondDeliveryIsSkipped() {
        when(consumed.claim(EVENT)).thenReturn(false);

        handler.handle(MediaEventHandler.PROCESSED, threeVariants("AVATAR"), null);

        verifyNoInteractions(users);
    }

    @Test
    void aFailureOfTheUserServiceGivesTheClaimBackAndIsRetryable() {
        doThrow(new IllegalStateException("the database is down"))
                .when(users)
                .imageProcessed(any(), any(), any(), any());

        assertThatThrownBy(() -> handler.handle(MediaEventHandler.PROCESSED, threeVariants("AVATAR"), null))
                .isInstanceOf(RetryableException.class);

        verify(consumed).release(EVENT);
    }

    @Test
    void aRedisThatDoesNotAnswerIsRetryableAndNothingIsChanged() {
        when(consumed.claim(any())).thenThrow(new IllegalStateException("redis is down"));

        assertThatThrownBy(() -> handler.handle(MediaEventHandler.PROCESSED, threeVariants("AVATAR"), null))
                .isInstanceOf(RetryableException.class);

        verifyNoInteractions(users);
    }

    @Test
    void aRegistryThatIsDownIsRetryable() {
        SchemaById down = id -> {
            throw new IOException("registry is down");
        };
        handler = new MediaEventHandler(down, consumed, users);

        assertThatThrownBy(() -> handler.handle(MediaEventHandler.PROCESSED, threeVariants("AVATAR"), null))
                .isInstanceOf(RetryableException.class);

        verifyNoInteractions(users);
    }

    @Test
    void bytesThatAreNotAnEventArePermanentlyWrong() {
        assertThatThrownBy(() -> handler.handle(MediaEventHandler.PROCESSED, new byte[] {1, 2, 3}, null))
                .isInstanceOf(PermanentException.class);
        assertThatThrownBy(() -> handler.handle(MediaEventHandler.PROCESSED, null, null))
                .isInstanceOf(PermanentException.class);
    }

    @Test
    void anOwnerThatIsNotAUuidIsPermanentlyWrongAndNothingIsClaimed() {
        byte[] event = processed("AVATAR", "not-a-uuid", List.of(variant("FULL", "http://cdn/a.webp", 10, 10)));

        assertThatThrownBy(() -> handler.handle(MediaEventHandler.PROCESSED, event, null))
                .isInstanceOf(PermanentException.class);

        verify(consumed, never()).claim(any());
        verifyNoInteractions(users);
    }

    @Test
    void aProcessedEventWithoutVariantsIsPermanentlyWrong() {
        byte[] event = processed("AVATAR", OWNER.toString(), List.of());

        assertThatThrownBy(() -> handler.handle(MediaEventHandler.PROCESSED, event, null))
                .isInstanceOf(PermanentException.class);

        verifyNoInteractions(users);
    }

    @Test
    void aTopicThatAccountDoesNotConsumeIsPermanentlyWrong() {
        assertThatThrownBy(() -> handler.handle("catalog.wallpaper.published.v1", threeVariants("AVATAR"), null))
                .isInstanceOf(PermanentException.class);
    }
}
