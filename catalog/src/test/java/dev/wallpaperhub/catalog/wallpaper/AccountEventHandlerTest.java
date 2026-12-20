package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.catalog.account.Author;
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
import java.util.function.ToLongFunction;
import org.apache.avro.Schema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** What catalog does for one account.user.profile-updated.v1 or account.user.deleted.v1, with the registry, Redis and the service replaced. */
class AccountEventHandlerTest {

    private static final String EVENT = "5c1a0b2e-0000-4000-8000-000000000002";
    private static final long OCCURRED = 1_796_464_800_000L;
    private static final int PROFILE_ID = 11;
    private static final int DELETED_ID = 12;

    private final Schema profileSchema = ContractSchemas.schema(AccountEventHandler.PROFILE_UPDATED);
    private final Schema deletedSchema = ContractSchemas.schema(AccountEventHandler.DELETED);

    private ConsumedEvents consumed;
    private WallpaperService wallpapers;
    private AccountEventHandler handler;
    private final List<String> collectionsDeletedOf = new ArrayList<>();
    private final ToLongFunction<String> collectionsOf = owner -> {
        collectionsDeletedOf.add(owner);
        return 0;
    };

    @BeforeEach
    void setUp() {
        SchemaById schemas = id -> id == PROFILE_ID ? profileSchema : deletedSchema;
        consumed = mock(ConsumedEvents.class);
        when(consumed.claim(any())).thenReturn(true);
        wallpapers = mock(WallpaperService.class);
        handler = new AccountEventHandler(schemas, consumed, wallpapers, collectionsOf);
    }

    private byte[] profile(String avatarUrl) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", EVENT);
        payload.put("userId", Fixtures.ALICE);
        payload.put("username", "alice_w");
        payload.put("displayName", "Alice W");
        payload.put("avatarUrl", avatarUrl);
        payload.put("occurredAt", OCCURRED);
        return AvroEvents.encode(PROFILE_ID, profileSchema, payload);
    }

    private byte[] deleted() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", EVENT);
        payload.put("userId", Fixtures.ALICE);
        payload.put("occurredAt", OCCURRED);
        return AvroEvents.encode(DELETED_ID, deletedSchema, payload);
    }

    @Test
    void aProfileUpdateGivesTheServiceTheWholeSnapshot() {
        handler.handle(AccountEventHandler.PROFILE_UPDATED, profile("http://cdn/a.webp"), null);

        ArgumentCaptor<Author> captor = ArgumentCaptor.forClass(Author.class);
        verify(consumed).claim(EVENT);
        verify(wallpapers).authorChanged(captor.capture());
        Author expected = new Author(Fixtures.ALICE, "alice_w", "Alice W", "http://cdn/a.webp");
        assertThat(captor.getValue()).isEqualTo(expected);
    }

    @Test
    void aProfileWithoutAnAvatarHasNoAvatarUrl() {
        handler.handle(AccountEventHandler.PROFILE_UPDATED, profile(null), null);

        ArgumentCaptor<Author> captor = ArgumentCaptor.forClass(Author.class);
        verify(wallpapers).authorChanged(captor.capture());
        assertThat(captor.getValue().avatarUrl()).isNull();
    }

    @Test
    void aDeletedUserGivesTheServiceTheUserId() {
        handler.handle(AccountEventHandler.DELETED, deleted(), null);

        verify(consumed).claim(EVENT);
        verify(wallpapers).authorDeleted(Fixtures.ALICE);
        assertThat(collectionsDeletedOf).containsExactly(Fixtures.ALICE);
    }

    @Test
    void aProfileChangeLeavesTheCollectionsAlone() {
        handler.handle(AccountEventHandler.PROFILE_UPDATED, profile(null), null);

        assertThat(collectionsDeletedOf).isEmpty();
    }

    @Test
    void theEventIdHeaderIsWhatIsClaimedWhenThereIsOne() {
        handler.handle(AccountEventHandler.DELETED, deleted(), "from-the-header");

        verify(consumed).claim("from-the-header");
    }

    @Test
    void aSecondDeliveryIsSkipped() {
        when(consumed.claim(EVENT)).thenReturn(false);

        handler.handle(AccountEventHandler.PROFILE_UPDATED, profile(null), null);
        handler.handle(AccountEventHandler.DELETED, deleted(), null);

        verifyNoInteractions(wallpapers);
    }

    @Test
    void aFailureToDeleteTheCollectionsGivesTheClaimBackAndIsRetryable() {
        SchemaById schemas = id -> deletedSchema;
        handler = new AccountEventHandler(schemas, consumed, wallpapers, owner -> {
            throw new IllegalStateException("the database is down");
        });

        assertThatThrownBy(() -> handler.handle(AccountEventHandler.DELETED, deleted(), null))
                .isInstanceOf(RetryableException.class);

        verify(consumed).release(EVENT);
    }

    @Test
    void aFailureOfTheServiceGivesTheClaimBackAndIsRetryable() {
        doThrow(new IllegalStateException("the database is down"))
                .when(wallpapers)
                .authorDeleted(any());

        assertThatThrownBy(() -> handler.handle(AccountEventHandler.DELETED, deleted(), null))
                .isInstanceOf(RetryableException.class);

        verify(consumed).release(EVENT);
    }

    @Test
    void aRedisThatDoesNotAnswerIsRetryableAndNothingIsChanged() {
        when(consumed.claim(any())).thenThrow(new IllegalStateException("redis is down"));

        assertThatThrownBy(() -> handler.handle(AccountEventHandler.PROFILE_UPDATED, profile(null), null))
                .isInstanceOf(RetryableException.class);

        verifyNoInteractions(wallpapers);
    }

    @Test
    void aRegistryThatIsDownIsRetryable() {
        SchemaById down = id -> {
            throw new IOException("registry is down");
        };
        handler = new AccountEventHandler(down, consumed, wallpapers, collectionsOf);

        assertThatThrownBy(() -> handler.handle(AccountEventHandler.DELETED, deleted(), null))
                .isInstanceOf(RetryableException.class);

        verifyNoInteractions(wallpapers);
    }

    @Test
    void bytesThatAreNotAnEventArePermanentlyWrong() {
        assertThatThrownBy(() -> handler.handle(AccountEventHandler.DELETED, new byte[] {1, 2, 3}, null))
                .isInstanceOf(PermanentException.class);
        assertThatThrownBy(() -> handler.handle(AccountEventHandler.DELETED, null, null))
                .isInstanceOf(PermanentException.class);
    }

    @Test
    void aTopicThatCatalogDoesNotConsumeIsPermanentlyWrong() {
        assertThatThrownBy(() -> handler.handle("account.user.registered.v1", deleted(), null))
                .isInstanceOf(PermanentException.class);
    }
}
