package dev.wallpaperhub.platform.idempotency;

/**
 * What {@link IdempotencyStore#claim} found under a key.
 *
 * @param outcome what the caller has to do
 * @param response the stored response, only for {@link Outcome#REPLAY}
 */
public record Claim(Outcome outcome, StoredResponse response) {

    public enum Outcome {
        /** The key was free and is now taken by this request: do the work, then {@code complete} or {@code release}. */
        PROCEED,
        /** The same request was answered before: send the stored response. */
        REPLAY,
        /** The same key with a different request ({@code idempotency.key-reused}). */
        REUSED,
        /** The first request is still running ({@code idempotency.in-progress}). */
        IN_PROGRESS
    }

    public static Claim proceed() {
        return new Claim(Outcome.PROCEED, null);
    }

    public static Claim replay(StoredResponse response) {
        return new Claim(Outcome.REPLAY, response);
    }

    public static Claim reused() {
        return new Claim(Outcome.REUSED, null);
    }

    public static Claim inProgress() {
        return new Claim(Outcome.IN_PROGRESS, null);
    }
}
