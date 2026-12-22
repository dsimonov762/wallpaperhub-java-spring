package dev.wallpaperhub.notification.mail;

/** A mail that a provider did not take. The message never holds the address or the text of the mail. */
public class MailFailure extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final boolean retryable;

    public MailFailure(String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.retryable = retryable;
    }

    /** True for a provider that does not answer or is busy; false for a mail the provider will never take (an address it refuses). */
    public boolean retryable() {
        return retryable;
    }
}
