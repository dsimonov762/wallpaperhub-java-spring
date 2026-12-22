package dev.wallpaperhub.notification.mail;

import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.MimeMessage;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;

/**
 * {@link MailSender} for an SMTP server. A mail that cannot be built (an address that is no address) or that the server refuses for
 * its recipient is a permanent failure; a server that does not answer, a timeout or a login that fails can work later. Plain text,
 * UTF-8, {@code Auto-Submitted: auto-generated} (RFC 3834).
 */
public final class SmtpMailSender implements MailSender {

    private final JavaMailSender sender;
    private final String from;

    public SmtpMailSender(JavaMailSender sender, String from) {
        this.sender = sender;
        this.from = from;
    }

    @Override
    public void send(MailJob job) {
        MimeMessage message = sender.createMimeMessage();
        try {
            MimeMessageHelper helper = new MimeMessageHelper(message, false, "UTF-8");
            helper.setFrom(from);
            helper.setTo(job.to());
            helper.setSubject(job.subject());
            helper.setText(job.body(), false);
            message.setHeader("Auto-Submitted", "auto-generated");
        } catch (MessagingException e) {
            throw new MailFailure("the mail cannot be built", false, e);
        }
        try {
            sender.send(message);
        } catch (MailException e) {
            String kind = e.getClass().getSimpleName();
            throw new MailFailure("the SMTP server did not take the mail: " + kind, !refused(e), e);
        }
    }

    /**
     * True when the server named an address that it will not accept: trying again cannot change that.
     * {@link JavaMailSender} puts the exception of a mail into {@link MailSendException#getMessageExceptions()},
     * not into the cause.
     */
    private static boolean refused(MailException failure) {
        if (failure instanceof MailSendException send) {
            for (Exception each : send.getMessageExceptions()) {
                if (each instanceof SendFailedException sent
                        && sent.getInvalidAddresses() != null
                        && sent.getInvalidAddresses().length > 0) {
                    return true;
                }
            }
        }
        return false;
    }
}
