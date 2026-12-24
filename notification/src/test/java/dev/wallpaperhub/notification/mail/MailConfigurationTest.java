package dev.wallpaperhub.notification.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.wallpaperhub.notification.metrics.NotificationMetrics;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Which sender the settings make: one provider, or two behind breakers, and the settings that stop the start. */
class MailConfigurationTest {

    private static final String KEY = "sg-secret-key";

    private final MailConfiguration configuration = new MailConfiguration();
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final NotificationMetrics metrics = new NotificationMetrics(new FakeMailQueue());

    private MailProperties properties(String provider, String failover, String apiKey) {
        MailProperties.Smtp smtp =
                new MailProperties.Smtp("localhost", 1025, "", "", Duration.ofSeconds(2), Duration.ofSeconds(5));
        String url = "http://localhost:9/mail";
        MailProperties.Http http = new MailProperties.Http(url, apiKey, Duration.ofSeconds(2), Duration.ofSeconds(5));
        return new MailProperties(
                true,
                provider,
                failover,
                "no-reply@wallpaperhub.local",
                smtp,
                http,
                Duration.ofMillis(500),
                10,
                Duration.ofSeconds(60),
                Duration.ofHours(24),
                Duration.ofSeconds(10),
                Duration.ofMinutes(15),
                5,
                Duration.ofSeconds(30));
    }

    private MailSender sender(String provider, String failover, String apiKey) {
        return configuration.emailSender(properties(provider, failover, apiKey), mapper, metrics);
    }

    @Test
    void smtpAloneIsTheSmtpSender() {
        assertThat(sender("smtp", "", "")).isInstanceOf(SmtpMailSender.class);
    }

    @Test
    void httpAloneIsTheHttpSender() {
        assertThat(sender("http", "", KEY)).isInstanceOf(HttpMailSender.class);
    }

    @Test
    void aFailoverProviderMakesTheFailoverSender() {
        assertThat(sender("smtp", "http", KEY)).isInstanceOf(FailoverMailSender.class);
        assertThat(sender("http", "smtp", KEY)).isInstanceOf(FailoverMailSender.class);
    }

    @Test
    void theHttpProviderNeedsAKeyEvenAsTheFailover() {
        assertThatThrownBy(() -> sender("smtp", "http", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MAIL_HTTP_API_KEY");
    }

    @Test
    void aProviderThatIsNotKnownStopsTheStart() {
        assertThatThrownBy(() -> sender("sendmail", "", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("sendmail");
        assertThatThrownBy(() -> sender("smtp", "carrier-pigeon", KEY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("carrier-pigeon");
    }

    @Test
    void theSameProviderTwiceStopsTheStartWithoutTheKeyInTheMessage() {
        assertThatThrownBy(() -> sender("http", "http", KEY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("same")
                .hasMessageNotContaining(KEY);
    }
}
