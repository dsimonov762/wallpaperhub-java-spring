package dev.wallpaperhub.media.users;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.media.asset.OwnerAssets;
import dev.wallpaperhub.platform.kafka.AvroEvents;
import dev.wallpaperhub.platform.kafka.SchemaById;
import dev.wallpaperhub.platform.kafka.consumer.ConsumedEvents;
import dev.wallpaperhub.platform.kafka.consumer.PermanentException;
import dev.wallpaperhub.platform.kafka.consumer.RetryableException;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What media does for one account.user.deleted.v1, with the registry, Redis and the cleanup replaced. */
class UserDeletedHandlerTest {

    private static final String EVENT = "5c1a0b2e-0000-4000-8000-000000000001";
    private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");

    private SchemaById schemas;
    private ConsumedEvents consumed;
    private OwnerAssets assets;
    private UserDeletedHandler handler;

    @BeforeEach
    void setUp() {
        schemas = id -> ContractSchemas.schema(UsersConfiguration.USER_DELETED);
        consumed = mock(ConsumedEvents.class);
        when(consumed.claim(any())).thenReturn(true);
        assets = mock(OwnerAssets.class);
        handler = new UserDeletedHandler(schemas, consumed, assets);
    }

    private static byte[] event(String userId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", EVENT);
        payload.put("userId", userId);
        payload.put(
                "occurredAt", Long.valueOf(Instant.parse("2026-12-02T10:00:00Z").toEpochMilli()));
        return AvroEvents.encode(7, ContractSchemas.schema(UsersConfiguration.USER_DELETED), payload);
    }

    @Test
    void theFirstDeliveryRemovesTheAssetsOfTheUser() {
        assertThat(handler.handle(event(USER.toString()), null)).isEqualTo(UserDeletedHandler.Outcome.REMOVED);

        verify(consumed).claim(EVENT);
        verify(assets).removeAllOf(USER);
    }

    @Test
    void theEventIdHeaderIsWhatIsClaimedWhenThereIsOne() {
        handler.handle(event(USER.toString()), "from-the-header");

        verify(consumed).claim("from-the-header");
    }

    @Test
    void aSecondDeliveryIsSkipped() {
        when(consumed.claim(EVENT)).thenReturn(false);

        assertThat(handler.handle(event(USER.toString()), null)).isEqualTo(UserDeletedHandler.Outcome.DUPLICATE);

        verify(assets, never()).removeAllOf(any());
    }

    @Test
    void aFailedCleanupGivesTheClaimBackAndIsRetryable() {
        doThrow(new IllegalStateException("storage is down")).when(assets).removeAllOf(USER);

        assertThatThrownBy(() -> handler.handle(event(USER.toString()), null))
                .isInstanceOf(RetryableException.class);

        verify(consumed).release(EVENT);
    }

    @Test
    void aRedisThatDoesNotAnswerIsRetryableAndNothingIsRemoved() {
        when(consumed.claim(any())).thenThrow(new IllegalStateException("redis is down"));

        assertThatThrownBy(() -> handler.handle(event(USER.toString()), null))
                .isInstanceOf(RetryableException.class);

        verify(assets, never()).removeAllOf(any());
    }

    @Test
    void aRegistryThatIsDownIsRetryable() {
        handler = new UserDeletedHandler(
                id -> {
                    throw new IOException("registry is down");
                },
                consumed,
                assets);

        assertThatThrownBy(() -> handler.handle(event(USER.toString()), null))
                .isInstanceOf(RetryableException.class);

        verify(assets, never()).removeAllOf(any());
    }

    @Test
    void bytesThatAreNotAnEventArePermanentlyWrong() {
        assertThatThrownBy(() -> handler.handle(new byte[] {1, 2, 3}, null))
                .isInstanceOf(PermanentException.class);
        assertThatThrownBy(() -> handler.handle(null, null)).isInstanceOf(PermanentException.class);
    }

    @Test
    void aUserIdThatIsNotAUuidIsPermanentlyWrongAndNothingIsClaimed() {
        assertThatThrownBy(() -> handler.handle(event("not-a-uuid"), null))
                .isInstanceOf(PermanentException.class);

        verify(consumed, never()).claim(any());
        verify(assets, never()).removeAllOf(any());
    }
}
