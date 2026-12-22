package dev.wallpaperhub.notification.mail;

/** One way of handing a mail to a provider (SMTP into Mailpit here, an HTTP API of a provider in N4b). */
public interface MailSender {

    /**
     * Hands one mail to the provider.
     *
     * @throws MailFailure when the provider did not take the mail; {@link MailFailure#retryable()} says whether a later try can work
     */
    void send(MailJob job);
}
