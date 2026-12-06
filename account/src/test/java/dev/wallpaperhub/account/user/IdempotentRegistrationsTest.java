package dev.wallpaperhub.account.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.platform.idempotency.IdempotencyStore;
import dev.wallpaperhub.platform.idempotency.StoredResponse;
import dev.wallpaperhub.platform.problem.AppException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

class IdempotentRegistrationsTest {

    private static final UUID ID = new UUID(0L, 7L);
    private static final String KEY = "6b0a3f6e-91c4-4f3a-8d2b-0c1f5e7a9d44";

    private RegistrationService service;
    private FakeIdempotency store;
    private IdempotentRegistrations registrations;

    @BeforeEach
    void setUp() {
        service = mock(RegistrationService.class);
        store = new FakeIdempotency();
        registrations =
                new IdempotentRegistrations(service, store, JsonMapper.builder().build());
        UserEntity carol = UserEntity.create(ID, "carol", "carol@example.test", "Carol C.", "en", Instant.EPOCH);
        when(service.register(any())).thenReturn(carol);
    }

    private static RegistrationRequest request(String password) {
        return new RegistrationRequest("carol", "Carol@Example.test", password, "Carol C.", null);
    }

    @Test
    void withoutAKeyTheRegistrationRunsEveryTime() {
        registrations.register(request("correct-horse"), null);
        registrations.register(request("correct-horse"), null);

        verify(service, times(2)).register(any());
    }

    @Test
    void theSameRequestAgainGetsTheFirstAnswerAndRegistersNobodyTwice() {
        ResponseEntity<UserResponse> first = registrations.register(request("correct-horse"), KEY);
        ResponseEntity<UserResponse> second = registrations.register(request("correct-horse"), KEY);

        verify(service, times(1)).register(any());
        assertThat(first.getStatusCode().value()).isEqualTo(201);
        assertThat(second.getStatusCode().value()).isEqualTo(201);
        assertThat(second.getHeaders().getFirst(HttpHeaders.LOCATION)).isEqualTo("/api/v1/users/" + ID);
        assertThat(second.getHeaders().getFirst(HttpHeaders.ETAG))
                .isEqualTo(first.getHeaders().getFirst(HttpHeaders.ETAG));
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(second.getBody().username()).isEqualTo("carol");
    }

    @Test
    void theKeyBelongsToTheRequestAndNotToThePassword() {
        registrations.register(request("correct-horse"), KEY);

        // the same person retries with another password: the account that exists is what they get
        ResponseEntity<UserResponse> again = registrations.register(request("another-battery"), KEY);

        assertThat(again.getStatusCode().value()).isEqualTo(201);
        verify(service, times(1)).register(any());
        assertThat(IdempotentRegistrations.requestHash(request("one-password")))
                .isEqualTo(IdempotentRegistrations.requestHash(request("another-password")));
    }

    @Test
    void theSameKeyForAnotherRegistrationIsReused() {
        registrations.register(request("correct-horse"), KEY);
        var other = new RegistrationRequest("dave", "dave@example.test", "correct-horse", "Dave", "de");

        assertThatThrownBy(() -> registrations.register(other, KEY)).isInstanceOfSatisfying(AppException.class, e -> {
            assertThat(e.status()).isEqualTo(409);
            assertThat(e.getMessage()).contains("idempotency.key-reused");
        });
        verify(service, times(1)).register(any());
    }

    @Test
    void theAddressIsComparedWithoutRegardToCase() {
        var upper = new RegistrationRequest("carol", "CAROL@EXAMPLE.TEST", "correct-horse", "Carol C.", null);
        var lower = new RegistrationRequest("carol", "carol@example.test", "correct-horse", "Carol C.", null);

        assertThat(IdempotentRegistrations.requestHash(upper)).isEqualTo(IdempotentRegistrations.requestHash(lower));
    }

    @Test
    void aRequestThatIsStillRunningIsInProgress() {
        store.claim("anon", KEY, IdempotentRegistrations.requestHash(request("correct-horse")));

        assertThatThrownBy(() -> registrations.register(request("correct-horse"), KEY))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.getMessage()).contains("idempotency.in-progress");
                });
        verify(service, never()).register(any());
    }

    @Test
    void aFailedRegistrationGivesTheKeyBackSoThatTheRetryRuns() {
        when(service.register(any())).thenThrow(AppException.conflict("user.username-taken"));

        assertThatThrownBy(() -> registrations.register(request("correct-horse"), KEY))
                .isInstanceOf(AppException.class);

        assertThat(store.holds("anon", KEY)).isFalse();
    }

    @Test
    void aStoreThatCannotBeReachedIsA503AndNobodyIsRegistered() {
        IdempotencyStore down = mock(IdempotencyStore.class);
        when(down.claim(any(), any(), any())).thenThrow(AppException.dependencyDown("redis"));
        var unavailable =
                new IdempotentRegistrations(service, down, JsonMapper.builder().build());

        assertThatThrownBy(() -> unavailable.register(request("correct-horse"), KEY))
                .isInstanceOfSatisfying(
                        AppException.class, e -> assertThat(e.status()).isEqualTo(503));
        verify(service, never()).register(any());
    }

    @Test
    void aRegistrationThatCouldNotBeRememberedIsStillAnswered() {
        var broken = new FakeIdempotency() {
            @Override
            public synchronized void complete(String principal, String key, StoredResponse response) {
                throw AppException.dependencyDown("redis");
            }
        };
        var registrationsOnBrokenStore = new IdempotentRegistrations(
                service, broken, JsonMapper.builder().build());

        ResponseEntity<UserResponse> answer = registrationsOnBrokenStore.register(request("correct-horse"), KEY);

        assertThat(answer.getStatusCode().value()).isEqualTo(201);
        assertThat(answer.getHeaders().getFirst(HttpHeaders.LOCATION)).isEqualTo("/api/v1/users/" + ID);
    }
}
