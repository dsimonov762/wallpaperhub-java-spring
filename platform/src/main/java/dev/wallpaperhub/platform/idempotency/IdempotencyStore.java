package dev.wallpaperhub.platform.idempotency;

/**
 * The results of requests that carry an {@code Idempotency-Key} (README 5.2; the layout is {@code idem:{service}:{principal}:{key}} of
 * contracts/db-schema/redis/keys.yaml). The principal (the user id, or {@code anon} for a public endpoint) is part of the key: a key that a client sends is not unique across users.
 * A store that cannot be reached answers {@code 503 upstream.unavailable}: running the request without the guarantee could create a duplicate.
 */
public interface IdempotencyStore {

    /** Takes the key for a request, or says what is there already. {@code requestHash} identifies the request (method, path, body). */
    Claim claim(String principal, String key, String requestHash);

    /** Stores the response of a request that this caller has claimed; it is replayed for 24 hours. */
    void complete(String principal, String key, StoredResponse response);

    /** Gives the key back after a failure, so that the client's retry runs again. */
    void release(String principal, String key);
}
