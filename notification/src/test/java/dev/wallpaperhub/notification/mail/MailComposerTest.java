package dev.wallpaperhub.notification.mail;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.platform.i18n.Messages;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The subject and the text of a mail, compared with the bundles of the contract, so a change of wording changes no test. */
class MailComposerTest {

    private final Messages messages = Messages.load(JsonMapper.builder().build());
    private final MailComposer composer = new MailComposer(messages);

    private MailJob compose(String locale, String key, Map<String, Object> args, String reasonLine) {
        return composer.compose("eml_1", "u1", "alice@example.org", locale, key, args, "Alice", reasonLine);
    }

    private String text(String locale, String key, Map<String, Object> args) {
        return messages.text(locale, key, args);
    }

    @Test
    void theTextIsGreetingBodySignatureAndFooterSeparatedByBlankLines() {
        MailJob job = compose("en", "welcome", Map.of(), null);

        String expected = String.join(
                "\n\n",
                text("en", "email.greeting", Map.of("name", "Alice")),
                text("en", "notification.welcome.email-body", Map.of()),
                text("en", "email.signature", Map.of()),
                text("en", "email.footer", Map.of()));
        assertThat(job.body()).isEqualTo(expected);
        assertThat(job.body()).startsWith("Hi Alice,");
    }

    @Test
    void theSubjectCanUseTheNameOfTheUser() {
        MailJob job = compose("en", "welcome", Map.of(), null);

        assertThat(job.subject()).isEqualTo(text("en", "notification.welcome.email-subject", Map.of("name", "Alice")));
        assertThat(job.subject()).contains("Alice");
    }

    @Test
    void theLanguageOfTheRecipientIsUsed() {
        MailJob job = compose("de", "wallpaper-published", Map.of("title", "Misty Peaks"), null);

        Map<String, Object> args = Map.of("title", "Misty Peaks");
        assertThat(job.subject()).isEqualTo(text("de", "notification.wallpaper-published.email-subject", args));
        assertThat(job.subject()).isNotEqualTo(text("en", "notification.wallpaper-published.email-subject", args));
        assertThat(job.body()).contains("Misty Peaks");
    }

    @Test
    void aModerationReasonIsAddedAfterTheBodyAndBeforeTheSignature() {
        MailJob job = compose("en", "wallpaper-moderated.REJECTED", Map.of("title", "Misty Peaks"), "not a wallpaper");

        String line = text("en", "notification.wallpaper-moderated.reason-line", Map.of("reason", "not a wallpaper"));
        assertThat(line).contains("not a wallpaper");
        assertThat(job.body()).contains("\n\n" + line + "\n\n" + text("en", "email.signature", Map.of()));
    }

    @Test
    void noReasonAndABlankReasonMakeNoLine() {
        String line = text("en", "notification.wallpaper-moderated.reason-line", Map.of("reason", ""));

        assertThat(compose("en", "wallpaper-moderated.APPROVED", Map.of("title", "T"), null).body())
                .doesNotContain(line);
        assertThat(compose("en", "wallpaper-moderated.APPROVED", Map.of("title", "T"), "  ").body())
                .doesNotContain(line);
    }

    @Test
    void theJobIsTheFirstAttemptAndHoldsWhoGetsIt() {
        MailJob job = compose("es", "asset-rejected", Map.of("reason", "x"), null);

        assertThat(job.id()).isEqualTo("eml_1");
        assertThat(job.userId()).isEqualTo("u1");
        assertThat(job.to()).isEqualTo("alice@example.org");
        assertThat(job.attempt()).isEqualTo(1);
    }

    @Test
    void aWordThatLooksLikeAPlaceholderInATitleIsLeftAlone() {
        MailJob job = compose("en", "wallpaper-published", Map.of("title", "{name} {{x}}"), null);

        assertThat(job.subject()).contains("{name} {{x}}");
    }
}
