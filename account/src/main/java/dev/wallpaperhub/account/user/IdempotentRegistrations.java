package dev.wallpaperhub.account.user;

import dev.wallpaperhub.platform.idempotency.Claim;
import dev.wallpaperhub.platform.idempotency.IdempotencyKey;
import dev.wallpaperhub.platform.idempotency.IdempotencyStore;
import dev.wallpaperhub.platform.idempotency.StoredResponse;
import dev.wallpaperhub.platform.problem.AppException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

    private static final Logger LOG = LoggerFactory.getLogger(IdempotentRegistrations.class);

    private final RegistrationService registrations;
    private final IdempotencyStore store;
    private final JsonMapper mapper;

    IdempotentRegistrations(RegistrationService registrations, IdempotencyStore store, JsonMapper mapper) {
        this.registrations = registrations;
        this.store = store;
        this.mapper = mapper;
    }

    ResponseEntity<UserResponse> register(RegistrationRequest request, String key) {
        if (key == null) {
            return created(registrations.register(request));
        }
        Claim claim = store.claim(IdempotencyKey.ANONYMOUS, key, requestHash(request));
        if (claim.outcome() == Claim.Outcome.REPLAY) {
            return replay(claim.response());
        }
        if (claim.outcome() == Claim.Outcome.REUSED) {
            throw AppException.conflict("idempotency.key-reused");
        }
        if (claim.outcome() == Claim.Outcome.IN_PROGRESS) {
            throw AppException.conflict("idempotency.in-progress");
        }
        ResponseEntity<UserResponse> answer;
        try {
            answer = created(registrations.register(request));
        } catch (RuntimeException e) {
            release(key);
            throw e;
        }
        try {
            String location = answer.getHeaders().getFirst(HttpHeaders.LOCATION);
            String etag = answer.getHeaders().getFirst(HttpHeaders.ETAG);
            Map<String, String> headers = Map.of(HttpHeaders.LOCATION, location, HttpHeaders.ETAG, etag);
            String body = mapper.writeValueAsString(answer.getBody());
            store.complete(IdempotencyKey.ANONYMOUS, key, new StoredResponse(201, headers, body));
        } catch (RuntimeException e) {
            // the account exists and the client must get its 201. A retry within the 60 s that the key still has is
            // answered
            // 409 in-progress; a later one is answered 409 user.username-taken.
            LOG.warn("the response of a registration could not be stored for its Idempotency-Key", e);
        }
        return answer;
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

    private void release(String key) {
        try {
            store.release(IdempotencyKey.ANONYMOUS, key);
        } catch (RuntimeException e) {
            LOG.warn("an Idempotency-Key could not be given back; it expires by itself in 60 s", e);
        }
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
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java platform", e);
        }
    }
}
