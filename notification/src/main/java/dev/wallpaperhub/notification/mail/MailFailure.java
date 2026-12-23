package dev.wallpaperhub.notification.mail;

import java.time.Duration;

/** A mail that a provider did not take. The message never holds the address or the text of the mail. */
public class MailFailure extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final boolean retryable;
    private final Duration retryAfter;

    public MailFailure(String message, boolean retryable, Throwable cause) {
        this(message, retryable, Duration.ZERO, cause);
    }

    /** @param retryAfter how long the provider asked to wait ({@code Retry-After}), or zero */
    public MailFailure(String message, boolean retryable, Duration retryAfter, Throwable cause) {
        super(message, cause);
        this.retryable = retryable;
        this.retryAfter = retryAfter;
    }

    /** True for a provider that does not answer or is busy; false for a mail it will never take (a refused address). */
    public boolean retryable() {
        return retryable;
    }

    /** The wait that the provider asked for before the next try, zero when it did not ask. */
    public Duration retryAfter() {
        return retryAfter;
    }
}
