package dev.wallpaperhub.account.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.wallpaperhub.account.keycloak.KeycloakAdmin;
import dev.wallpaperhub.platform.problem.AppException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** The order of the two steps of deleting an account; that they share a transaction is Spring's, not tested here. */
class DeletionServiceTest {

    private static final UUID ID = UUID.fromString("00000000-0000-4000-8000-000000000001");

    private UserService users;
    private KeycloakAdmin keycloak;
    private DeletionService service;

    @BeforeEach
    void setUp() {
        users = mock(UserService.class);
        keycloak = mock(KeycloakAdmin.class);
        service = new DeletionService(users, keycloak);
    }

    private static AppException problem(Runnable call) {
        try {
            call.run();
        } catch (AppException e) {
            return e;
        }
        throw new AssertionError("expected an AppException");
    }

    @Test
    void theProfileIsDeletedAndThenTheKeycloakUserIsDisabled() {
        service.delete(ID, ID, false);

        InOrder order = inOrder(users, keycloak);
        order.verify(users).delete(ID, ID, false);
        order.verify(keycloak).disableUser(ID);
    }

    @Test
    void aDeletionThatIsRefusedNeverAsksKeycloak() {
        doThrow(AppException.forbidden(null)).when(users).delete(ID, ID, false);

        AppException e = problem(() -> service.delete(ID, ID, false));

        assertThat(e.status()).isEqualTo(403);
        verifyNoInteractions(keycloak);
    }

    @Test
    void aKeycloakThatIsDownFailsTheDeletionSoThatTheTransactionRollsBack() {
        doThrow(AppException.dependencyDown("keycloak")).when(keycloak).disableUser(ID);

        AppException e = problem(() -> service.delete(ID, ID, false));

        assertThat(e.status()).isEqualTo(503);
    }
}
