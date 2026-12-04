package dev.wallpaperhub.account.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.account.keycloak.KeycloakAdmin;
import dev.wallpaperhub.account.keycloak.KeycloakRefusedException;
import dev.wallpaperhub.account.keycloak.NewKeycloakUser;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;

/** The registration flow with Keycloak, the database and the profile service replaced by test doubles. */
class RegistrationServiceTest {

    private static final UUID ID = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final String PASSWORD = "Correct-horse-1";

    private KeycloakAdmin keycloak;
    private UserRepository repository;
    private UserService users;
    private RegistrationService service;

    @BeforeEach
    void setUp() {
        keycloak = mock(KeycloakAdmin.class);
        repository = mock(UserRepository.class);
        users = mock(UserService.class);
        service = new RegistrationService(keycloak, repository, users);
        when(keycloak.createUser(any())).thenReturn(ID);
        UserEntity created = UserEntity.create(ID, "carol", "carol@example.test", "Carol C.", "en", Instant.EPOCH);
        when(users.createProfile(any(), any(), any(), any(), any())).thenReturn(created);
    }

    private UserEntity register() {
        return service.register(new RegistrationRequest("carol", "Carol@Example.test", PASSWORD, "Carol C.", null));
    }

    private static RuntimeException failure(Runnable call) {
        try {
            call.run();
        } catch (RuntimeException e) {
            return e;
        }
        throw new AssertionError("expected a failure");
    }

    private static AppException problem(Runnable call) {
        if (failure(call) instanceof AppException e) {
            return e;
        }
        throw new AssertionError("expected an AppException");
    }

    private void keycloakRefuses(KeycloakRefusedException.Reason reason) {
        when(keycloak.createUser(any())).thenThrow(new KeycloakRefusedException(reason));
    }

    private void profileFails(RuntimeException failure) {
        when(users.createProfile(any(), any(), any(), any(), any())).thenThrow(failure);
    }

    @Test
    void createsTheUserInKeycloakFirstAndThenTheProfileWithTheIdOfKeycloak() {
        UserEntity user = register();

        ArgumentCaptor<NewKeycloakUser> sent = ArgumentCaptor.forClass(NewKeycloakUser.class);
        verify(keycloak).createUser(sent.capture());
        assertThat(sent.getValue().username()).isEqualTo("carol");
        assertThat(sent.getValue().email()).isEqualTo("carol@example.test");
        assertThat(sent.getValue().locale()).isEqualTo("en");
        verify(users).createProfile(ID, "carol", "carol@example.test", "Carol C.", "en");
        assertThat(user.getId()).isEqualTo(ID);
        verify(keycloak, never()).deleteUser(any());
    }

    @Test
    void theGivenLocaleIsKept() {
        service.register(new RegistrationRequest("carol", "carol@example.test", PASSWORD, "Carol C.", "de"));

        verify(users).createProfile(ID, "carol", "carol@example.test", "Carol C.", "de");
    }

    @Test
    void aPasswordThatIsTheUsernameIsRefusedBeforeAnythingIsAsked() {
        RegistrationRequest request = new RegistrationRequest("carol_12", "c@example.test", "CAROL_12", "Carol", null);

        RuntimeException e = failure(() -> service.register(request));

        assertThat(e).isInstanceOf(ValidationFailedException.class);
        verifyNoInteractions(keycloak, repository, users);
    }

    @Test
    void aTakenUsernameIsRefusedBeforeKeycloakIsAsked() {
        when(repository.existsByUsername("carol")).thenReturn(true);

        AppException e = problem(this::register);

        assertThat(e.status()).isEqualTo(409);
        assertThat(e.code()).isEqualTo("user.username-taken");
        assertThat(e.args()).containsEntry("username", "carol");
        verifyNoInteractions(keycloak);
    }

    @Test
    void aTakenAddressIsRefusedBeforeKeycloakIsAsked() {
        when(repository.existsByEmail("carol@example.test")).thenReturn(true);

        AppException e = problem(this::register);

        assertThat(e.code()).isEqualTo("user.email-taken");
        verifyNoInteractions(keycloak);
    }

    @Test
    void whatKeycloakRefusesIsTranslatedIntoTheCodesOfTheContract() {
        keycloakRefuses(KeycloakRefusedException.Reason.USERNAME_TAKEN);
        AppException name = problem(this::register);
        assertThat(name.code()).isEqualTo("user.username-taken");

        keycloakRefuses(KeycloakRefusedException.Reason.EMAIL_TAKEN);
        AppException email = problem(this::register);
        assertThat(email.code()).isEqualTo("user.email-taken");

        keycloakRefuses(KeycloakRefusedException.Reason.PASSWORD);
        RuntimeException password = failure(this::register);
        assertThat(password).isInstanceOf(ValidationFailedException.class);

        keycloakRefuses(KeycloakRefusedException.Reason.INVALID);
        AppException invalid = problem(this::register);
        assertThat(invalid.status()).isEqualTo(400);

        verifyNoInteractions(users);
    }

    @Test
    void aProfileThatCannotBeSavedRemovesTheKeycloakUserAgain() {
        IllegalStateException failure = new IllegalStateException("database is down");
        profileFails(failure);

        RuntimeException thrown = failure(this::register);

        assertThat(thrown).isSameAs(failure);
        verify(keycloak).deleteUser(ID);
    }

    @Test
    void aRaceOnTheUniqueIndexIsAConflictAndTheKeycloakUserIsRemoved() {
        String message = "duplicate key value violates unique constraint \"users_email_uq\"";
        profileFails(new DataIntegrityViolationException(message));

        AppException e = problem(this::register);

        assertThat(e.code()).isEqualTo("user.email-taken");
        verify(keycloak).deleteUser(ID);
    }

    @Test
    void ifTheKeycloakUserCannotBeRemovedEitherTheOriginalFailureIsStillTheAnswer() {
        IllegalStateException failure = new IllegalStateException("database is down");
        profileFails(failure);
        doThrow(AppException.dependencyDown("keycloak")).when(keycloak).deleteUser(ID);

        RuntimeException thrown = failure(this::register);

        assertThat(thrown).isSameAs(failure);
    }
}
