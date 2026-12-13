package dev.wallpaperhub.account.user;

import dev.wallpaperhub.platform.idempotency.IdempotencyKey;
import dev.wallpaperhub.platform.idempotency.IdempotencyStore;
import dev.wallpaperhub.platform.idempotency.IdempotentOperation;
import dev.wallpaperhub.platform.idempotency.StoredResponse;
import java.net.URI;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /registrations} with the {@code Idempotency-Key} of the contract (README 5.2). Without a key the registration runs as it
 * is. With a key, the same request again gets the first {@code 201} back and registers nobody a second time; the same key for another
 * request is {@code 409 idempotency.key-reused}, and while the first request still runs {@code 409 idempotency.in-progress}. Only a
 * registration that was made is remembered: a request that failed gives the key back, so the client's retry runs again.
 *
 * <p>The endpoint is public, so the principal of the key is {@code anon}. The request is identified by its user name, e-mail address,
 * display name and locale, never by the password: not even a hash of it is stored in Redis (a password of a person is guessable from a
 * hash). The price: a retry with another password under the same key gets the first answer, the account that exists.
 */
@Component
class IdempotentRegistrations {

    private final RegistrationService registrations;
    private final IdempotentOperation idempotent;
    private final JsonMapper mapper;

    IdempotentRegistrations(RegistrationService registrations, IdempotencyStore store, JsonMapper mapper) {
        this.registrations = registrations;
        this.idempotent = new IdempotentOperation(store);
        this.mapper = mapper;
    }

    ResponseEntity<UserResponse> register(RegistrationRequest request, String key) {
        return idempotent.run(
                IdempotencyKey.ANONYMOUS,
                key,
                () -> requestHash(request),
                () -> created(registrations.register(request)),
                this::remember,
                this::replay);
    }

    private StoredResponse remember(ResponseEntity<UserResponse> answer) {
        String location = answer.getHeaders().getFirst(HttpHeaders.LOCATION);
        String etag = answer.getHeaders().getFirst(HttpHeaders.ETAG);
        Map<String, String> headers = Map.of(HttpHeaders.LOCATION, location, HttpHeaders.ETAG, etag);
        return new StoredResponse(201, headers, mapper.writeValueAsString(answer.getBody()));
    }

    private static ResponseEntity<UserResponse> created(UserEntity user) {
        return ResponseEntity.created(URI.create("/api/v1/users/" + user.getId()))
                .eTag(Long.toString(user.getVersion()))
                .body(UserResponse.of(user));
    }

    private ResponseEntity<UserResponse> replay(StoredResponse response) {
        return ResponseEntity.created(URI.create(response.headers().get(HttpHeaders.LOCATION)))
                .header(HttpHeaders.ETAG, response.headers().get(HttpHeaders.ETAG))
                .body(mapper.readValue(response.body(), UserResponse.class));
    }

    /** The identity of the request: what it asks for, without the password. */
    static String requestHash(RegistrationRequest request) {
        String identity = String.join(
                "\n",
                "POST /api/v1/registrations",
                request.username(),
                request.email().toLowerCase(Locale.ROOT),
                request.displayName(),
                String.valueOf(request.locale()));
        return IdempotencyKey.requestHash(identity);
    }
}
