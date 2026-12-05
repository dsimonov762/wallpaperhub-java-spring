package dev.wallpaperhub.account.user;

import dev.wallpaperhub.account.keycloak.KeycloakAdmin;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Deleting an account: the soft delete, the audit entry and the {@code UserDeleted} event ({@link UserService#delete}) and then the
 * disabling of the Keycloak user, in one transaction. When Keycloak cannot be reached the answer is {@code 503} and the user is
 * not deleted, so the call can simply be repeated; the other order would leave a deleted profile whose owner can still sign in.
 * The transaction is open while Keycloak is asked (a few seconds at most, the timeouts of the client).
 */
@Service
class DeletionService {

    private final UserService users;
    private final KeycloakAdmin keycloak;

    DeletionService(UserService users, KeycloakAdmin keycloak) {
        this.users = users;
        this.keycloak = keycloak;
    }

    @Transactional
    void delete(UUID id, UUID actor, boolean actorIsAdmin) {
        users.delete(id, actor, actorIsAdmin);
        keycloak.disableUser(id);
    }
}
