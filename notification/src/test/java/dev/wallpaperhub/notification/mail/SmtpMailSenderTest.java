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

    private JavaMailSender javaMail;
    private SmtpMailSender sender;

    @BeforeEach
    void setUp() {
        javaMail = mock(JavaMailSender.class);
        when(javaMail.createMimeMessage()).thenAnswer(call -> new MimeMessage(Session.getInstance(new Properties())));
        sender = new SmtpMailSender(javaMail, FROM);
    }

    private static MailJob job(String to) {
        return new MailJob("eml_1", "u1", to, "Your wallpaper “Misty” is published", "Hi Alice,\n\nBody ü", 1);
    }

    @Test
    void theMailHasTheSenderTheRecipientTheSubjectAndThePlainText() throws Exception {
        sender.send(job("alice@example.org"));

        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(javaMail).send(sent.capture());
        MimeMessage message = sent.getValue();
        assertThat(message.getFrom()).extracting(Address::toString).containsExactly(FROM);
        assertThat(message.getAllRecipients()).extracting(Address::toString).containsExactly("alice@example.org");
        assertThat(message.getSubject()).isEqualTo("Your wallpaper “Misty” is published");
        assertThat(message.getContent()).isEqualTo("Hi Alice,\n\nBody ü");
        assertThat(message.getContentType()).startsWith("text/plain");
        assertThat(message.getHeader("Auto-Submitted")).containsExactly("auto-generated");
    }

    @Test
    void anAddressThatIsNoAddressIsRefusedForGoodAndNothingIsSent() {
        assertThatThrownBy(() -> sender.send(job("alice smith@example.org")))
                .isInstanceOfSatisfying(MailFailure.class, e -> assertThat(e.retryable()).isFalse());

        verify(javaMail, never()).send(any(MimeMessage.class));
    }

    @Test
    void aServerThatDoesNotAnswerIsWorthATryLater() {
        doThrow(new MailSendException("connection refused")).when(javaMail).send(any(MimeMessage.class));

        assertThatThrownBy(() -> sender.send(job("alice@example.org")))
                .isInstanceOfSatisfying(MailFailure.class, e -> assertThat(e.retryable()).isTrue());
    }

    @Test
    void aLoginThatFailsIsWorthATryLater() {
        doThrow(new MailAuthenticationException("535")).when(javaMail).send(any(MimeMessage.class));

        assertThatThrownBy(() -> sender.send(job("alice@example.org")))
                .isInstanceOfSatisfying(MailFailure.class, e -> assertThat(e.retryable()).isTrue());
    }

    @Test
    void aRecipientTheServerRefusesIsRefusedForGood() throws Exception {
        Address[] invalid = {new InternetAddress("alice@example.org")};
        Exception refused = new SendFailedException("550", null, new Address[0], new Address[0], invalid);
        doThrow(new MailSendException("refused", refused)).when(javaMail).send(any(MimeMessage.class));

        assertThatThrownBy(() -> sender.send(job("alice@example.org")))
                .isInstanceOfSatisfying(MailFailure.class, e -> assertThat(e.retryable()).isFalse());
    }

    @Test
    void theMessageOfAFailureHasNeitherTheAddressNorTheText() {
        doThrow(new MailSendException("alice@example.org said no")).when(javaMail).send(any(MimeMessage.class));

        assertThatThrownBy(() -> sender.send(job("alice@example.org")))
                .hasMessageNotContaining("alice@example.org")
                .hasMessageNotContaining("Body");
    }
}
