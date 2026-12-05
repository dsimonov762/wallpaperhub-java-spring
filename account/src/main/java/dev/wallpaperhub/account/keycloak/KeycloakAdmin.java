package dev.wallpaperhub.account.keycloak;

import java.util.UUID;

/**
 * The part of the Keycloak admin API that account-service uses (README 3, "Registration (creates the Keycloak user via admin API)").
 * Both calls fail with {@code AppException} {@code 503 upstream.unavailable} when Keycloak does not answer or refuses the
 * service's own credentials.
 */
public interface KeycloakAdmin {

    /**
     * Creates an enabled user with a permanent password and returns its id (the {@code sub} of its tokens).
     *
     * @throws KeycloakRefusedException when Keycloak already has the name or the address, or refuses the password
     */
    UUID createUser(NewKeycloakUser user);

    /** Removes a user; an unknown id is not an error. Used to undo a registration whose profile could not be saved. */
    void deleteUser(UUID id);
}
