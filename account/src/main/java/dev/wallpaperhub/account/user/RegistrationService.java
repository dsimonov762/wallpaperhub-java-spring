package dev.wallpaperhub.account.user;

import dev.wallpaperhub.account.keycloak.KeycloakAdmin;
import dev.wallpaperhub.account.keycloak.KeycloakRefusedException;
import dev.wallpaperhub.account.keycloak.NewKeycloakUser;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/**
 * Registration (README 4.1 step 1): the user is created in Keycloak first, because its id is the id of the profile (the
 * {@code sub} of its tokens), then the profile row, the audit entry and the {@code UserRegistered} outbox row are written in one
 * transaction ({@link UserService#createProfile}). When that transaction fails, the Keycloak user is deleted again.
 *
 * <p>If that deletion fails as well (Keycloak went away in between), the user stays in Keycloak without a profile; the log says
 * which id. A later registration with the same name then answers {@code user.username-taken}.
 */
@Service
class RegistrationService {

    private static final Logger LOG = LoggerFactory.getLogger(RegistrationService.class);

    private static final int MIN_PASSWORD_LENGTH = 8;
    private static final String DEFAULT_LOCALE = "en";

    private final KeycloakAdmin keycloak;
    private final UserRepository repository;
    private final UserService users;

    RegistrationService(KeycloakAdmin keycloak, UserRepository repository, UserService users) {
        this.keycloak = keycloak;
        this.repository = repository;
        this.users = users;
    }

    UserEntity register(RegistrationRequest request) {
        String username = request.username();
        String email = request.email().toLowerCase(Locale.ROOT);
        String locale = request.locale() == null ? DEFAULT_LOCALE : request.locale();
        if (request.password().equalsIgnoreCase(username)) {
            throw new ValidationFailedException(List.of(passwordIssue()));
        }
        if (repository.existsByUsername(username)) {
            throw usernameTaken(username);
        }
        if (repository.existsByEmail(email)) {
            throw emailTaken();
        }
        NewKeycloakUser user = new NewKeycloakUser(username, email, request.password(), request.displayName(), locale);
        UUID id = createInKeycloak(user);
        try {
            return users.createProfile(id, username, email, request.displayName(), locale);
        } catch (RuntimeException e) {
            undo(id);
            throw translate(e, username);
        }
    }

    private UUID createInKeycloak(NewKeycloakUser user) {
        try {
            return keycloak.createUser(user);
        } catch (KeycloakRefusedException e) {
            throw switch (e.reason()) {
                case USERNAME_TAKEN -> usernameTaken(user.username());
                case EMAIL_TAKEN -> emailTaken();
                case PASSWORD -> new ValidationFailedException(List.of(passwordIssue()));
                case INVALID -> new AppException(400, "validation-failed", null, Map.of());
            };
        }
    }

    private void undo(UUID id) {
        try {
            keycloak.deleteUser(id);
        } catch (RuntimeException e) {
            LOG.error("Registration failed and the Keycloak user {} could not be removed: {}", id, e.getMessage());
        }
    }

    /** A race with another registration: the unique index of the table says which name was taken. */
    private static RuntimeException translate(RuntimeException e, String username) {
        if (e instanceof DataIntegrityViolationException) {
            String message = String.valueOf(e.getMessage());
            if (message.contains("users_email_uq")) {
                return emailTaken();
            }
            if (message.contains("users_username_uq")) {
                return usernameTaken(username);
            }
        }
        return e;
    }

    private static ValidationFailedException.Issue passwordIssue() {
        return new ValidationFailedException.Issue("password", "PasswordPolicy", Map.of("min", MIN_PASSWORD_LENGTH));
    }

    private static AppException usernameTaken(String username) {
        return new AppException(409, "conflict", "user.username-taken", Map.of("username", username));
    }

    private static AppException emailTaken() {
        return AppException.conflict("user.email-taken");
    }
}
