package dev.wallpaperhub.notification.mail;

/**
 * One e-mail that waits in {@code queue:email:*}. It holds the address of the recipient (PII, like the registration event): never log it.
 *
 * @param id {@code eml_} and the id of the event that made it, so an event that is handled twice queues one mail
 * @param attempt 1 for the first try
 */
public record MailJob(String id, String userId, String to, String subject, String body, int attempt) {

    public MailJob nextAttempt() {
        return new MailJob(id, userId, to, subject, body, attempt + 1);
    }
}
