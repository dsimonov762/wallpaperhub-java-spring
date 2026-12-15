package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.wallpaperhub.platform.kafka.consumer.PermanentException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Each topic goes to the handler of the service it comes from, and no other topic is accepted. */
class CatalogEventsTest {

    private static final byte[] VALUE = {1};

    private MediaEventHandler media;
    private AccountEventHandler account;
    private CatalogEvents events;

    @BeforeEach
    void setUp() {
        media = mock(MediaEventHandler.class);
        account = mock(AccountEventHandler.class);
        events = new CatalogEvents(media, account);
    }

    @Test
    void mediaTopicsGoToTheMediaHandler() {
        events.handle(MediaEventHandler.PROCESSED, VALUE, "e1");
        events.handle(MediaEventHandler.REJECTED, VALUE, "e2");

        verify(media).handle(MediaEventHandler.PROCESSED, VALUE, "e1");
        verify(media).handle(MediaEventHandler.REJECTED, VALUE, "e2");
        verifyNoInteractions(account);
    }

    @Test
    void accountTopicsGoToTheAccountHandler() {
        events.handle(AccountEventHandler.PROFILE_UPDATED, VALUE, "e1");
        events.handle(AccountEventHandler.DELETED, VALUE, "e2");

        verify(account).handle(AccountEventHandler.PROFILE_UPDATED, VALUE, "e1");
        verify(account).handle(AccountEventHandler.DELETED, VALUE, "e2");
        verifyNoInteractions(media);
    }

    @Test
    void anotherTopicIsPermanentlyWrong() {
        assertThatThrownBy(() -> events.handle("notification.email.sent.v1", VALUE, null))
                .isInstanceOf(PermanentException.class);

        verifyNoInteractions(media, account);
    }

    @Test
    void theConsumerReadsTheTwoMediaAndTheTwoAccountTopics() {
        assertThat(CatalogEvents.TOPICS)
                .containsExactly(
                        "media.asset.processed.v1",
                        "media.asset.rejected.v1",
                        "account.user.profile-updated.v1",
                        "account.user.deleted.v1");
    }
}
