package dev.wallpaperhub.account.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.account.audit.AuditWriter;
import dev.wallpaperhub.account.outbox.OutboxMessage;
import dev.wallpaperhub.account.outbox.OutboxWriter;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** What a user becomes when media-service reports an image (README 5.6), with the repository, the outbox, the audit and the cache replaced. */
class UserServiceImageEventsTest {

    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");
    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID BOB = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final String ASSET = "ast_01HXZ3Q8K5N2V7B9C4D6F8G0JM";
    private static final String OTHER = "ast_01HXZ3Q8K5N2V7B9C4D6F8G0JN";
    private static final String URL = "http://cdn/a/1920.webp";

    private UserRepository users;
    private OutboxWriter outbox;
    private AuditWriter audit;
    private UserCache cache;
    private UserService service;
    private UserEntity alice;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        outbox = mock(OutboxWriter.class);
        audit = mock(AuditWriter.class);
        cache = mock(UserCache.class);
        service = new UserService(users, outbox, audit, Clock.fixed(NOW, ZoneOffset.UTC), cache);
        alice = UserEntity.create(ALICE, "alice", "alice@example.com", "Alice", "en", Instant.EPOCH);
        when(users.findById(ALICE)).thenReturn(Optional.of(alice));
    }

    @Test
    void aProcessedAvatarGetsItsUrlAndTheProfileUpdatedEventCarriesIt() {
        alice.changeAvatar(ASSET, null);

        boolean changed = service.imageProcessed(ALICE, ImageKind.AVATAR, ASSET, URL);

        assertThat(changed).isTrue();
        assertThat(alice.getAvatarAssetId()).isEqualTo(ASSET);
        assertThat(alice.getAvatarUrl()).isEqualTo(URL);
        verify(audit).record(isNull(), eq("AVATAR_PROCESSED"), eq(ALICE.toString()), any(), any());
        verify(cache).evict(ALICE);
        ArgumentCaptor<OutboxMessage> event = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox).add(event.capture());
        assertThat(event.getValue().topic()).isEqualTo("account.user.profile-updated.v1");
        assertThat(event.getValue().payload()).containsEntry("avatarUrl", URL);
    }

    @Test
    void aProcessedBannerGetsItsUrlWithoutAnEvent() {
        alice.changeBanner(ASSET, null);

        boolean changed = service.imageProcessed(ALICE, ImageKind.BANNER, ASSET, URL);

        assertThat(changed).isTrue();
        assertThat(alice.getBannerUrl()).isEqualTo(URL);
        verify(audit).record(isNull(), eq("BANNER_PROCESSED"), eq(ALICE.toString()), any(), any());
        verifyNoInteractions(outbox);
    }

    @Test
    void aProcessedImageOfAnotherAssetChangesNothing() {
        alice.changeAvatar(OTHER, null);

        boolean changed = service.imageProcessed(ALICE, ImageKind.AVATAR, ASSET, URL);

        assertThat(changed).isFalse();
        assertThat(alice.getAvatarUrl()).isNull();
        verifyNoInteractions(audit, outbox, cache);
    }

    @Test
    void aProcessedImageThatTheUserHasNotLinkedYetChangesNothing() {
        boolean changed = service.imageProcessed(ALICE, ImageKind.AVATAR, ASSET, URL);

        assertThat(changed).isFalse();
        verifyNoInteractions(audit, outbox, cache);
    }

    @Test
    void aProcessedImageWithTheUrlThatIsThereAlreadyChangesNothing() {
        alice.changeAvatar(ASSET, URL);

        boolean changed = service.imageProcessed(ALICE, ImageKind.AVATAR, ASSET, URL);

        assertThat(changed).isFalse();
        verifyNoInteractions(audit, outbox, cache);
    }

    @Test
    void anUnknownOrDeletedUserIsNotAnError() {
        alice.changeAvatar(ASSET, null);
        alice.markDeleted(NOW);

        assertThat(service.imageProcessed(ALICE, ImageKind.AVATAR, ASSET, URL)).isFalse();
        assertThat(service.imageProcessed(BOB, ImageKind.AVATAR, ASSET, URL)).isFalse();
        assertThat(service.imageRejected(ALICE, ImageKind.AVATAR, ASSET)).isFalse();
        assertThat(service.imageRejected(BOB, ImageKind.AVATAR, ASSET)).isFalse();
        verifyNoInteractions(audit, outbox, cache);
    }

    @Test
    void aRejectedImageThatIsStillPendingIsUnlinked() {
        alice.changeAvatar(ASSET, null);

        boolean changed = service.imageRejected(ALICE, ImageKind.AVATAR, ASSET);

        assertThat(changed).isTrue();
        assertThat(alice.getAvatarAssetId()).isNull();
        assertThat(alice.getAvatarUrl()).isNull();
        verify(audit).record(isNull(), eq("AVATAR_REJECTED"), eq(ALICE.toString()), any(), any());
        verify(cache).evict(ALICE);
        verifyNoInteractions(outbox);
    }

    @Test
    void aRejectedImageThatIsAlreadyShownIsNotTakenAway() {
        alice.changeBanner(ASSET, URL);

        boolean changed = service.imageRejected(ALICE, ImageKind.BANNER, ASSET);

        assertThat(changed).isFalse();
        assertThat(alice.getBannerAssetId()).isEqualTo(ASSET);
        verifyNoInteractions(audit, outbox, cache);
    }

    @Test
    void aRejectedImageOfAnotherAssetChangesNothing() {
        alice.changeAvatar(OTHER, null);

        boolean changed = service.imageRejected(ALICE, ImageKind.AVATAR, ASSET);

        assertThat(changed).isFalse();
        assertThat(alice.getAvatarAssetId()).isEqualTo(OTHER);
        verifyNoInteractions(audit, outbox, cache);
    }
}
