package dev.wallpaperhub.platform.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.platform.problem.AppException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** The orchestration that account, media and catalog share, against a store in memory. */
class IdempotentOperationTest {

    private static final String USER = "u1";

    /** The semantics of the Redis store (RedisIdempotencyStoreTest holds that one to them), plus ways to make it fail. */
    private static final class MemoryStore implements IdempotencyStore {

        private final Map<String, String> hashes = new HashMap<>();
        private final Map<String, StoredResponse> responses = new HashMap<>();
        boolean failComplete;
        boolean failRelease;

        @Override
        public Claim claim(String principal, String key, String requestHash) {
            String id = principal + ":" + key;
            String known = hashes.putIfAbsent(id, requestHash);
            if (known == null) {
                return Claim.proceed();
            }
            if (!known.equals(requestHash)) {
                return Claim.reused();
            }
            StoredResponse response = responses.get(id);
            return response == null ? Claim.inProgress() : Claim.replay(response);
        }

        @Override
        public void complete(String principal, String key, StoredResponse response) {
            if (failComplete) {
                throw AppException.dependencyDown("redis");
            }
            responses.put(principal + ":" + key, response);
        }

        @Override
        public void release(String principal, String key) {
            if (failRelease) {
                throw AppException.dependencyDown("redis");
            }
            hashes.remove(principal + ":" + key);
            responses.remove(principal + ":" + key);
        }
    }

    private final MemoryStore store = new MemoryStore();
    private final IdempotentOperation operation = new IdempotentOperation(store);
    private final AtomicInteger runs = new AtomicInteger();

    private static StoredResponse stored(String answer) {
        return new StoredResponse(201, Map.of(), answer);
    }

    private String exec(String principal, String key, String hash, Supplier<String> work) {
        return operation.run(principal, key, () -> hash, work, IdempotentOperationTest::stored, StoredResponse::body);
    }

    private String run(String key, String hash) {
        return exec(USER, key, hash, () -> "answer " + runs.incrementAndGet());
    }

    private static String fail() {
        throw AppException.notFound("media.asset-not-found");
    }

    @Test
    void withoutAKeyTheWorkRunsEveryTimeAndNothingIsAsked() {
        String first = run(null, "h");
        String second = run(null, "h");

        assertThat(first).isEqualTo("answer 1");
        assertThat(second).isEqualTo("answer 2");
        assertThat(store.hashes).isEmpty();
    }

    @Test
    void theSameRequestAgainGetsTheFirstAnswerAndTheWorkRunsOnce() {
        String first = run("k", "h");
        String second = run("k", "h");

        assertThat(first).isEqualTo("answer 1");
        assertThat(second).isEqualTo("answer 1");
        assertThat(runs.get()).isEqualTo(1);
    }

    @Test
    void theKeyOfAnotherUserIsAnotherKey() {
        run("k", "h");

        String other = exec("u2", "k", "h", () -> "other");

        assertThat(other).isEqualTo("other");
    }

    @Test
    void theSameKeyForAnotherRequestIsRefused() {
        run("k", "h");

        Throwable failure = catchThrowable(() -> run("k", "another"));

        assertThat(((AppException) failure).code()).isEqualTo("idempotency.key-reused");
        assertThat(runs.get()).isEqualTo(1);
    }

    @Test
    void whileTheFirstRequestRunsTheSecondIsRefused() {
        store.claim(USER, "k", "h");

        Throwable failure = catchThrowable(() -> run("k", "h"));

        assertThat(((AppException) failure).code()).isEqualTo("idempotency.in-progress");
        assertThat(runs.get()).isZero();
    }

    @Test
    void aFailedRequestGivesTheKeyBackAndTheRetryRuns() {
        Throwable failure = catchThrowable(() -> exec(USER, "k", "h", IdempotentOperationTest::fail));

        String retry = run("k", "h");

        assertThat(((AppException) failure).code()).isEqualTo("media.asset-not-found");
        assertThat(retry).isEqualTo("answer 1");
    }

    @Test
    void aKeyThatCannotBeGivenBackDoesNotHideTheFailureOfTheWork() {
        store.failRelease = true;

        Throwable failure = catchThrowable(() -> exec(USER, "k", "h", IdempotentOperationTest::fail));

        assertThat(((AppException) failure).code()).isEqualTo("media.asset-not-found");
    }

    @Test
    void anAnswerThatCannotBeStoredIsStillGivenToTheClient() {
        store.failComplete = true;

        String answer = run("k", "h");

        assertThat(answer).isEqualTo("answer 1");
    }

    @Test
    void theHashIsOnlyComputedForARequestWithAKey() {
        AtomicInteger hashed = new AtomicInteger();

        Supplier<String> hash = () -> "h" + hashed.incrementAndGet();
        operation.run(USER, null, hash, () -> "x", IdempotentOperationTest::stored, StoredResponse::body);

        assertThat(hashed.get()).isZero();
    }
}
