package dev.wallpaperhub.notification.mail;

/** Told about every try of the {@link MailWorker}, for the metrics. It must not throw and must not block. */
public interface MailObserver {

    /** Observes nothing. */
    MailObserver NONE = (template, sent) -> {};

    /**
     * One try ended.
     *
     * @param template the event that made the mail ({@link MailJob#template()}), {@code unknown} when the job has none
     * @param sent true when the provider took the mail, false when the try failed (a retry is another try)
     */
    void tried(String template, boolean sent);
}
