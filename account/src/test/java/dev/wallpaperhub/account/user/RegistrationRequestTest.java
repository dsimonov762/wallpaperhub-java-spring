package dev.wallpaperhub.account.user;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The constraints of RegistrationRequest in account.yaml, checked with the same Bean Validation that the web layer uses. */
class RegistrationRequestTest {

    private static final Validator VALIDATOR =
            Validation.buildDefaultValidatorFactory().getValidator();
    private static final String PASSWORD = "Correct-horse-1";
    private static final String EMAIL = "a@example.test";

    private static List<String> invalid(RegistrationRequest request) {
        List<String> names = new ArrayList<>();
        for (ConstraintViolation<RegistrationRequest> violation : VALIDATOR.validate(request)) {
            names.add(violation.getPropertyPath().toString());
        }
        Collections.sort(names);
        return names;
    }

    private static RegistrationRequest user(String username) {
        return new RegistrationRequest(username, EMAIL, PASSWORD, "A", null);
    }

    @Test
    void aCompleteRequestIsValidWithAndWithoutALocale() {
        List<String> without = invalid(new RegistrationRequest("carol_1", EMAIL, PASSWORD, "Carol", null));
        List<String> with = invalid(new RegistrationRequest("carol_1", EMAIL, PASSWORD, "Carol", "es"));

        assertThat(without).isEmpty();
        assertThat(with).isEmpty();
    }

    @Test
    void everyRequiredFieldIsRequired() {
        List<String> names = invalid(new RegistrationRequest(null, null, null, null, null));

        assertThat(names).containsExactly("displayName", "email", "password", "username");
    }

    @Test
    void theUsernameIsThreeToThirtyLowerCaseLettersDigitsAndUnderscores() {
        List<String> tooShort = invalid(user("ab"));
        List<String> upper = invalid(user("Carol"));
        List<String> tooLong = invalid(user("a".repeat(31)));
        List<String> dash = invalid(user("carol-1"));
        List<String> longest = invalid(user("a".repeat(30)));

        assertThat(tooShort).containsExactly("username");
        assertThat(upper).containsExactly("username");
        assertThat(tooLong).containsExactly("username");
        assertThat(dash).containsExactly("username");
        assertThat(longest).isEmpty();
    }

    @Test
    void thePasswordIsAtLeastEightCharactersLong() {
        RegistrationRequest request = new RegistrationRequest("carol", EMAIL, "short", "A", null);

        List<String> names = invalid(request);

        assertThat(names).containsExactly("password");
    }

    @Test
    void theDisplayNameIsNotBlankAndAtMostSixtyCharactersLong() {
        RegistrationRequest blank = new RegistrationRequest("carol", EMAIL, PASSWORD, "  ", null);
        RegistrationRequest tooLong = new RegistrationRequest("carol", EMAIL, PASSWORD, "n".repeat(61), null);

        List<String> blankNames = invalid(blank);
        List<String> tooLongNames = invalid(tooLong);

        assertThat(blankNames).containsExactly("displayName");
        assertThat(tooLongNames).containsExactly("displayName");
    }

    @Test
    void theLocaleIsOneOfTheSupportedLanguages() {
        RegistrationRequest request = new RegistrationRequest("carol", EMAIL, PASSWORD, "A", "fr");

        List<String> names = invalid(request);

        assertThat(names).containsExactly("locale");
    }

    @Test
    void theAddressIsAnAddress() {
        RegistrationRequest request = new RegistrationRequest("carol", "not an address", PASSWORD, "A", null);

        List<String> names = invalid(request);

        assertThat(names).containsExactly("email");
    }

    @Test
    void theTextFormHasNoPassword() {
        String text = user("carol").toString();

        assertThat(text).doesNotContain(PASSWORD);
    }
}
