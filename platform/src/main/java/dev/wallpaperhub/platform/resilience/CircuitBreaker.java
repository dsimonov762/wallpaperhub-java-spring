package dev.wallpaperhub.platform.resilience;

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * Stops asking a dependency that keeps failing: after {@code threshold} failures in a row the breaker is open and every call is
 * refused at once for {@code openFor}; then one call is let through (half open), and its result closes the breaker or opens it
 * again. Chaos scenario media-down: a clean, fast 503 instead of a wait for the timeout of every request. Used for the
 * dependencies of the services (media, Keycloak, account).
 *
 * <p>Only failures of the dependency count (it does not answer, or answers with a server error); an answer such as
 * {@code 404} is a working dependency.
 */
public final class CircuitBreaker {

    /** What {@link #state()} returns, as the {@code circuit_breaker_state} gauge of docs/OBSERVABILITY.md has it. */
    public static final int CLOSED = 0;

    public static final int HALF_OPEN = 1;
    public static final int OPEN = 2;

    private final int threshold;
    private final long openForNanos;
    private final LongSupplier nanoTime;
    private int failures;
    private boolean open;
    private boolean trialRunning;
    private long openedAt;

    public CircuitBreaker(int threshold, Duration openFor, LongSupplier nanoTime) {
        this.threshold = threshold;
        this.openForNanos = openFor.toNanos();
        this.nanoTime = nanoTime;
    }

    /** Whether a call may be made now. A {@code true} must be followed by {@link #success()} or {@link #failure()}. */
    public synchronized boolean allow() {
        if (!open) {
            return true;
        }
        if (nanoTime.getAsLong() - openedAt >= openForNanos && !trialRunning) {
            trialRunning = true; // half open: this one call decides
            return true;
        }
        return false;
    }

    public synchronized void success() {
        failures = 0;
        open = false;
        trialRunning = false;
    }

    public synchronized void failure() {
        trialRunning = false;
        failures++;
        if (open || failures >= threshold) {
            open = true;
            openedAt = nanoTime.getAsLong();
        }
    }

    public synchronized boolean isOpen() {
        return open;
    }

    /**
     * {@link #CLOSED} while calls pass, {@link #OPEN} while they are refused, {@link #HALF_OPEN} from the moment {@code openFor} is over (or a
     * trial call is running) until a result closes or reopens the breaker.
     */
    public synchronized int state() {
        if (!open) {
            return CLOSED;
        }
        if (trialRunning || nanoTime.getAsLong() - openedAt >= openForNanos) {
            return HALF_OPEN;
        }
        return OPEN;
    }
}
