package dev.wallpaperhub.account.user;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * The body of {@code POST /registrations} (RegistrationRequest of account.yaml). {@code locale} is optional and defaults to
 * {@code en}. The password rules beyond the length (not the same as the username) are checked by {@link RegistrationService}.
 */
public record RegistrationRequest(
        @NotNull @Size(min = 3, max = 30) @Pattern(regexp = "[a-z0-9_]+")
        String username,

        @NotNull @Email @Size(max = 254) String email,
        @NotNull @Size(min = 8, max = 128) String password,

        @NotNull @Size(min = 1, max = 60) @Pattern(regexp = ".*\\S.*")
        String displayName,

        @Pattern(regexp = "en|de|es") String locale) {

    /** Never the password: a request that ends up in a log line or an exception message must not leak it. */
    @Override
    public String toString() {
        return "RegistrationRequest[username=" + username + "]";
    }
}
