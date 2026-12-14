package dev.wallpaperhub.platform.idempotency;

import dev.wallpaperhub.platform.problem.AppException;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * An operation that runs at most once per {@code Idempotency-Key} (README 5.2): the part that every {@code POST} with the header shares.
 *
 * <ul>
 *   <li>Without a key the work simply runs.
 *   <li>With a key, the same request again gets the first response back ({@code replay}) and the work does not run a second time.
 *   <li>The same key for another request is {@code 409 idempotency.key-reused}; while the first request still runs, {@code 409
 *       idempotency.in-progress}.
 *   <li>Only a request that succeeded is remembered: when the work throws, the key is given back, so the client's retry runs again.
 *   <li>When the response cannot be stored after the work was done, the client still gets its answer (the work cannot be undone); a retry
 *       within the 60 s that the key still has is answered {@code in-progress}, a later one runs the work again.
 * </ul>
 *
 * What the request is (its hash), what is stored of the answer and how a stored answer becomes a response again are the caller's.
 */
public final class IdempotentOperation {

    private static final Logger LOG = LoggerFactory.getLogger(IdempotentOperation.class);

    private final IdempotencyStore store;

    public IdempotentOperation(IdempotencyStore store) {
        this.store = store;
    }

    /**
     * Runs {@code work} at most once for the {@code key}; without a key it just runs.
     *
     * @param principal the user id, or {@link IdempotencyKey#ANONYMOUS} for a public endpoint
     * @param key the {@code Idempotency-Key} of the request, or {@code null}
     * @param requestHash identifies the request (method, path and what it asks for); only evaluated for a request with a key
     * @param work does the work of the request
     * @param remember what is stored of the answer, as it is replayed
     * @param replay the answer again, from what was stored
     * @return the answer of {@code work}, or the stored answer of the first request with this key
     */
    public <T> T run(
            String principal,
            String key,
            Supplier<String> requestHash,
            Supplier<T> work,
            Function<T, StoredResponse> remember,
            Function<StoredResponse, T> replay) {
        if (key == null) {
            return work.get();
        }
        Claim claim = store.claim(principal, key, requestHash.get());
        if (claim.outcome() == Claim.Outcome.REPLAY) {
            return replay.apply(claim.response());
        }
        if (claim.outcome() == Claim.Outcome.REUSED) {
            throw AppException.conflict("idempotency.key-reused");
        }
        if (claim.outcome() == Claim.Outcome.IN_PROGRESS) {
            throw AppException.conflict("idempotency.in-progress");
        }
        T answer;
        try {
            answer = work.get();
        } catch (RuntimeException e) {
            release(principal, key);
            throw e;
        }
        try {
            store.complete(principal, key, remember.apply(answer));
        } catch (RuntimeException e) {
            LOG.warn("the response of a request could not be stored for its Idempotency-Key", e);
        }
        return answer;
    }

    private void release(String principal, String key) {
        try {
            store.release(principal, key);
        } catch (RuntimeException e) {
            LOG.warn("an Idempotency-Key could not be given back; it expires by itself in 60 s", e);
        }
    }
}
