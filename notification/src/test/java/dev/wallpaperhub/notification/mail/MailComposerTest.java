package dev.wallpaperhub.notification.mail;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.platform.i18n.Messages;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The subject and the text of a mail, compared with the bundles of the contract, so a change of wording changes no test. */
class MailComposerTest {

    private final Messages messages = Messages.load(JsonMapper.builder().build());
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-01T10:00:00Z"));
    private final MailComposer composer = new MailComposer(messages, clock);

    private MailJob compose(String locale, String key, Map<String, Object> args, String reason) {
        return composer.compose("eml_1", "u1", "alice@example.org", locale, key, args, "Alice", reason);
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

        Map<String, Object> args = Map.of("name", "Alice");
        String expected = text("en", "notification.welcome.email-subject", args);
        assertThat(job.subject()).isEqualTo(expected);
        assertThat(job.subject()).contains("Alice");
    }

    @Test
    void theLanguageOfTheRecipientIsUsed() {
        MailJob job = compose("de", "wallpaper-published", Map.of("title", "Misty Peaks"), null);

        String key = "notification.wallpaper-published.email-subject";
        Map<String, Object> args = Map.of("title", "Misty Peaks");
        assertThat(job.subject()).isEqualTo(text("de", key, args));
        assertThat(job.subject()).isNotEqualTo(text("en", key, args));
        assertThat(job.body()).contains("Misty Peaks");
    }

    @Test
    void aModerationReasonIsAddedAfterTheBodyAndBeforeTheSignature() {
        Map<String, Object> args = Map.of("title", "Misty Peaks");
        MailJob job = compose("en", "wallpaper-moderated.REJECTED", args, "not a wallpaper");

        String reasonKey = "notification.wallpaper-moderated.reason-line";
        String line = text("en", reasonKey, Map.of("reason", "not a wallpaper"));
        String signature = text("en", "email.signature", Map.of());
        assertThat(line).contains("not a wallpaper");
        assertThat(job.body()).contains("\n\n" + line + "\n\n" + signature);
    }

    @Test
    void noReasonAndABlankReasonMakeNoLine() {
        String line = text("en", "notification.wallpaper-moderated.reason-line", Map.of("reason", ""));
        Map<String, Object> args = Map.of("title", "T");

        MailJob none = compose("en", "wallpaper-moderated.APPROVED", args, null);
        MailJob blank = compose("en", "wallpaper-moderated.APPROVED", args, "  ");
        assertThat(none.body()).doesNotContain(line);
        assertThat(blank.body()).doesNotContain(line);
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
        Map<String, Object> args = Map.of("title", "{name} {{x}}");
        MailJob job = compose("en", "wallpaper-published", args, null);

        assertThat(job.subject()).contains("{name} {{x}}");
    }

    @Test
    void theJobKnowsTheEventAndWhenItWasMade() {
        MailJob job = compose("en", "wallpaper-moderated.REJECTED", Map.of("title", "T"), "x");

        assertThat(job.template()).isEqualTo("wallpaper-moderated.REJECTED");
        long expected = Instant.parse("2026-12-01T10:00:00Z").toEpochMilli();
        assertThat(job.createdAt()).isEqualTo(expected);
        assertThat(job.attempt()).isEqualTo(1);
    }
}
