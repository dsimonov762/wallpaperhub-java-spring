package dev.wallpaperhub.notification.mail;

/**
 * One e-mail that waits in {@code queue:email:*}. It holds the address of the recipient (PII, like the registration event): never log it.
 *
 * @param id {@code eml_} and the id of the event that made it, so an event that is handled twice queues one mail
 * @param attempt 1 for the first try
 * @param template the event that made the mail ({@code welcome}, {@code wallpaper-moderated.REJECTED}, ...), the label of the metric;
 *     null in a job that was queued before this field existed
 * @param createdAt when the job was made (epoch ms): after {@code give-up-after} the worker stops trying; 0 in a job that was queued
 *     before this field existed (it counts as new)
 */
public record MailJob(
        String id,
        String userId,
        String to,
        String subject,
        String body,
        int attempt,
        String template,
        long createdAt) {

    public MailJob nextAttempt() {
        return new MailJob(id, userId, to, subject, body, attempt + 1, template, createdAt);
    }

    /** The age of the job at {@code nowMillis}; zero when the creation time is not known. */
    public long ageMillis(long nowMillis) {
        return createdAt <= 0 ? 0 : Math.max(0, nowMillis - createdAt);
    }
}
