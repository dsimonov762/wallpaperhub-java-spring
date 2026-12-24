package dev.wallpaperhub.notification.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.mail.Address;
import jakarta.mail.SendFailedException;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

/** The mail that goes to the SMTP server, and how a failure of the server is sorted into "try later" and "never". */
class SmtpMailSenderTest {

    private static final String FROM = "no-reply@wallpaperhub.local";
    private static final String SUBJECT = "Your wallpaper “Misty” is published";
    private static final String BODY = "Hi Alice,\n\nBody ü";

    private JavaMailSender javaMail;
    private SmtpMailSender sender;

    @BeforeEach
    void setUp() {
        javaMail = mock(JavaMailSender.class);
        Session session = Session.getInstance(new Properties());
        when(javaMail.createMimeMessage()).thenAnswer(call -> new MimeMessage(session));
        sender = new SmtpMailSender(javaMail, FROM);
    }

    private static MailJob job(String to) {
        return new MailJob("eml_1", "u1", to, SUBJECT, BODY, 1, "welcome", 0);
    }

    private void sendFails(RuntimeException failure) {
        doThrow(failure).when(javaMail).send(any(MimeMessage.class));
    }

    private static boolean retryableFailure(Throwable thrown) {
        assertThat(thrown).isInstanceOf(MailFailure.class);
        return ((MailFailure) thrown).retryable();
    }

    @Test
    void theMailHasTheSenderTheRecipientTheSubjectAndThePlainText() throws Exception {
        sender.send(job("alice@example.org"));

        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(javaMail).send(sent.capture());
        MimeMessage message = sent.getValue();
        Address[] recipients = message.getAllRecipients();
        assertThat(message.getFrom()).extracting(Address::toString).containsExactly(FROM);
        assertThat(recipients).extracting(Address::toString).containsExactly("alice@example.org");
        assertThat(message.getSubject()).isEqualTo(SUBJECT);
        assertThat(message.getContent()).isEqualTo(BODY);
        assertThat(message.getContentType()).startsWith("text/plain");
        assertThat(message.getHeader("Auto-Submitted")).containsExactly("auto-generated");
    }

    @Test
    void anAddressThatIsNoAddressIsRefusedForGoodAndNothingIsSent() {
        Throwable thrown = catchFailure(job("alice smith@example.org"));

        assertThat(retryableFailure(thrown)).isFalse();
        verify(javaMail, never()).send(any(MimeMessage.class));
    }

    @Test
    void aServerThatDoesNotAnswerIsWorthATryLater() {
        sendFails(new MailSendException("connection refused"));

        assertThat(retryableFailure(catchFailure(job("alice@example.org")))).isTrue();
    }

    @Test
    void aLoginThatFailsIsWorthATryLater() {
        sendFails(new MailAuthenticationException("535"));

        assertThat(retryableFailure(catchFailure(job("alice@example.org")))).isTrue();
    }

    @Test
    void aRecipientTheServerRefusesIsRefusedForGood() throws Exception {
        Address[] none = new Address[0];
        Address[] invalid = {new InternetAddress("alice@example.org")};
        Exception refused = new SendFailedException("550", null, none, none, invalid);
        // the shape of JavaMailSenderImpl: no cause, the exception of the mail in the map
        sendFails(new MailSendException(Map.of("mail", refused)));

        assertThat(retryableFailure(catchFailure(job("alice@example.org")))).isFalse();
    }

    @Test
    void theMessageOfAFailureHasNeitherTheAddressNorTheText() {
        sendFails(new MailSendException("alice@example.org said no"));

        assertThatThrownBy(() -> sender.send(job("alice@example.org")))
                .hasMessageNotContaining("alice@example.org")
                .hasMessageNotContaining("Body");
    }

    private Throwable catchFailure(MailJob job) {
        try {
            sender.send(job);
        } catch (MailFailure failure) {
            return failure;
        }
        throw new AssertionError("the mail was sent");
    }
}
