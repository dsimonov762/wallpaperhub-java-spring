package dev.wallpaperhub.notification.mail;

import dev.wallpaperhub.platform.i18n.Messages;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds the subject and the text of a mail from the bundles of contracts/i18n: the subject is {@code email-subject} of the event, the
 * text is {@code email.greeting}, {@code email-body}, the reason line when there is a reason, {@code email.signature} and {@code
 * email.footer}, separated by blank lines. The text is plain text.
 */
public final class MailComposer {

    private static final String REASON_LINE = "notification.wallpaper-moderated.reason-line";

    private final Messages messages;
    private final Clock clock;

    public MailComposer(Messages messages, Clock clock) {
        this.messages = messages;
        this.clock = clock;
    }

    /**
     * Makes the job for one mail.
     *
     * @param key the event, as in {@code notification.<key>.email-subject}
     * @param args the arguments of the texts of the event ({@code title}, {@code reason}, ...)
     * @param name how the greeting addresses the user
     * @param reasonLine the reason of a moderation, or {@code null}
     */
    public MailJob compose(
            String jobId,
            String userId,
            String to,
            String locale,
            String key,
            Map<String, Object> args,
            String name,
            String reasonLine) {
        String prefix = "notification." + key + ".";
        Map<String, Object> greeting = Map.of("name", name);
        Map<String, Object> withName = new LinkedHashMap<>(args);
        withName.put("name", name);
        String subject = messages.text(locale, prefix + "email-subject", withName);
        String body = messages.text(locale, prefix + "email-body", withName);
        List<String> parts = new ArrayList<>();
        parts.add(messages.text(locale, "email.greeting", greeting));
        parts.add(body);
        if (reasonLine != null && !reasonLine.isBlank()) {
            parts.add(messages.text(locale, REASON_LINE, Map.of("reason", reasonLine)));
        }
        parts.add(messages.text(locale, "email.signature", Map.of()));
        parts.add(messages.text(locale, "email.footer", Map.of()));
        return new MailJob(jobId, userId, to, subject, String.join("\n\n", parts), 1, key, clock.millis());
    }
}
