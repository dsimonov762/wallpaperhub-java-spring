package dev.wallpaperhub.notification.preferences;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.account.FakeUserDirectory;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

/** The preferences: the defaults, the replacement with its ETag and the answers to a stale one. */
class PreferencesControllerTest {

    private FakePreferencesStore store;
    private FakeUserDirectory users;
    private PreferencesController controller;
    private Authentication alice;

    @BeforeEach
    void setUp() {
        store = new FakePreferencesStore();
        users = new FakeUserDirectory().with(Fixtures.ALICE, "de");
        controller = new PreferencesController(new PreferencesService(store, users, Fixtures.clock()));
        alice = new UsernamePasswordAuthenticationToken(Fixtures.ALICE, null, List.of());
    }

    private static PreferencesBody body(String locale, boolean email, boolean inApp, boolean digest) {
        return new PreferencesBody(
                locale, new PreferencesBody.Channels(email, inApp), new PreferencesBody.Digest(digest));
    }

    private static String etag(ResponseEntity<?> answer) {
        return answer.getHeaders().getFirst(HttpHeaders.ETAG);
    }

    @Test
    void untilTheyAreChangedTheDefaultsApplyWithTheLanguageOfTheProfile() {
        ResponseEntity<PreferencesBody> answer = controller.get(alice);

        assertThat(answer.getBody()).isEqualTo(body("de", true, true, true));
        assertThat(etag(answer)).isEqualTo("\"0\"");
    }

    @Test
    void theLanguageIsEnglishWhenAccountDoesNotAnswer() {
        users.down = true;

        assertThat(controller.get(alice).getBody().locale()).isEqualTo("en");
    }

    @Test
    void theLanguageIsEnglishWhenAccountKnowsNoSuchUserOrLanguage() {
        FakeUserDirectory strange = new FakeUserDirectory().with(Fixtures.BOB, "fr");
        PreferencesController other =
                new PreferencesController(new PreferencesService(store, strange, Fixtures.clock()));
        Authentication bob = new UsernamePasswordAuthenticationToken(Fixtures.BOB, null, List.of());

        assertThat(other.get(bob).getBody().locale()).isEqualTo("en");
        assertThat(other.get(alice).getBody().locale()).isEqualTo("en");
    }

    @Test
    void aReplacementIsStoredAndTheVersionGoesUp() {
        ResponseEntity<PreferencesBody> first = controller.replace(alice, "\"0\"", body("es", false, true, false));
        ResponseEntity<PreferencesBody> second = controller.replace(alice, "\"1\"", body("en", true, true, true));

        assertThat(first.getBody()).isEqualTo(body("es", false, true, false));
        assertThat(etag(first)).isEqualTo("\"1\"");
        assertThat(etag(second)).isEqualTo("\"2\"");
        assertThat(controller.get(alice).getBody()).isEqualTo(body("en", true, true, true));
    }

    @Test
    void whatWasStoredIsWhatTheNextReadGivesEvenWhenTheProfileSaysOtherwise() {
        controller.replace(alice, "\"0\"", body("es", true, true, true));

        assertThat(controller.get(alice).getBody().locale()).isEqualTo("es");
    }

    @Test
    void aStaleVersionIsA409AndChangesNothing() {
        controller.replace(alice, "\"0\"", body("es", true, true, true));

        Throwable failure = catchThrowable(() -> controller.replace(alice, "\"0\"", body("en", false, false, false)));

        assertThat(Fixtures.status(failure)).isEqualTo(409);
        assertThat(Fixtures.code(failure)).isEqualTo("request.version-conflict");
        assertThat(controller.get(alice).getBody().locale()).isEqualTo("es");
    }

    @Test
    void anIfMatchThatIsNotAVersionNeverMatches() {
        Throwable failure = catchThrowable(() -> controller.replace(alice, "\"abc\"", body("en", true, true, true)));

        assertThat(Fixtures.status(failure)).isEqualTo(409);
    }

    @Test
    void withoutIfMatchTheReplacementApplies() {
        ResponseEntity<PreferencesBody> answer = controller.replace(alice, null, body("de", true, false, true));

        assertThat(answer.getStatusCode().value()).isEqualTo(200);
        assertThat(etag(answer)).isEqualTo("\"1\"");
    }

    @Test
    void thePreferencesOfOneUserAreNotThoseOfAnother() {
        controller.replace(alice, "\"0\"", body("es", false, false, false));
        Authentication bob = new UsernamePasswordAuthenticationToken(Fixtures.BOB, null, List.of());

        assertThat(controller.get(bob).getBody().channels().email()).isTrue();
        assertThat(etag(controller.get(bob))).isEqualTo("\"0\"");
    }
}
