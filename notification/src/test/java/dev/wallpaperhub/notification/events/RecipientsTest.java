package dev.wallpaperhub.notification.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.account.FakeUserDirectory;
import dev.wallpaperhub.notification.preferences.FakePreferencesStore;
import dev.wallpaperhub.notification.preferences.Preferences;
import dev.wallpaperhub.platform.problem.AppException;
import org.junit.jupiter.api.Test;

/** How a locale of an event or a profile becomes one of the three languages. */
class RecipientsTest {

    @Test
    void theThreeLanguagesAreKept() {
        assertThat(Recipients.language("en")).isEqualTo("en");
        assertThat(Recipients.language("de")).isEqualTo("de");
        assertThat(Recipients.language("es")).isEqualTo("es");
    }

    @Test
    void aRegionIsCutOffAndTheCaseIgnored() {
        assertThat(Recipients.language("de-AT")).isEqualTo("de");
        assertThat(Recipients.language("ES")).isEqualTo("es");
    }

    @Test
    void anythingElseIsEnglish() {
        assertThat(Recipients.language("fr")).isEqualTo("en");
        assertThat(Recipients.language("")).isEqualTo("en");
        assertThat(Recipients.language(null)).isEqualTo("en");
    }

    private final FakePreferencesStore preferences = new FakePreferencesStore();
    private final FakeUserDirectory users = new FakeUserDirectory().with(Fixtures.ALICE, "de");
    private final Recipients recipients = new Recipients(preferences, users);

    @Test
    void withoutPreferencesBothChannelsAreOnAndTheProfileGivesTheLanguage() {
        Recipients.Recipient recipient = recipients.of(Fixtures.ALICE, null);

        assertThat(recipient.locale()).isEqualTo("de");
        assertThat(recipient.inApp()).isTrue();
        assertThat(recipient.email()).isTrue();
        assertThat(recipient.user().email()).isEqualTo(Fixtures.ALICE + "@example.org");
    }

    @Test
    void theLanguageOfTheEventIsUsedBeforeTheProfileButTheProfileIsStillAskedForTheMail() {
        Recipients.Recipient recipient = recipients.of(Fixtures.ALICE, "es");

        assertThat(recipient.locale()).isEqualTo("es");
        assertThat(recipient.user()).isNotNull();
    }

    @Test
    void storedPreferencesWinAndAMailThatIsOffNeedsNoProfile() {
        preferences.stored.put(Fixtures.ALICE, new Preferences("es", false, true, true, 1));
        users.down = true;

        Recipients.Recipient recipient = recipients.of(Fixtures.ALICE, "de");

        assertThat(recipient.locale()).isEqualTo("es");
        assertThat(recipient.email()).isFalse();
        assertThat(recipient.user()).isNull();
    }

    @Test
    void anUnknownUserIsNobody() {
        assertThat(recipients.of(Fixtures.BOB, null)).isNull();
    }

    @Test
    void anAccountThatDoesNotAnswerIsAnError() {
        users.down = true;

        assertThatThrownBy(() -> recipients.of(Fixtures.ALICE, null)).isInstanceOf(AppException.class);
    }
}
