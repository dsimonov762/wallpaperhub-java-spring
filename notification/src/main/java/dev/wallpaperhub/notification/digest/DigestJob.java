package dev.wallpaperhub.notification.digest;

import dev.wallpaperhub.notification.account.UserDirectory;
import dev.wallpaperhub.notification.account.UserInfo;
import dev.wallpaperhub.notification.events.Recipients;
import dev.wallpaperhub.notification.mail.MailComposer;
import dev.wallpaperhub.notification.mail.MailJob;
import dev.wallpaperhub.notification.mail.MailQueue;
import dev.wallpaperhub.notification.preferences.Preferences;
import dev.wallpaperhub.notification.preferences.PreferencesStore;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.problem.AppException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.IsoFields;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The weekly digest (README 4.4 and 9): the wallpapers that catalog shows first are asked for once, then every user that notification
 * knows gets a mail in his language, through the same queue and worker as every other mail (so retries, failover and the metrics
 * apply). A user gets it when the digest <b>and</b> the e-mail channel are on (what nobody has stored is on). The job id of a mail is
 * made from the user and the ISO week, so running the digest twice in a week queues each mail once.
 *
 * <p>Catalog that does not answer skips the whole digest (README 8), there is nothing to show; account that does not answer skips that
 * user. Nothing of a user (address, name) is logged, only counts.
 */
public class DigestJob {

    private static final Logger LOG = LoggerFactory.getLogger(DigestJob.class);
    private static final String KEY = "digest";
    private static final String ITEM = "notification.digest.item";

    /**
     * What a run did. {@code considered} is every user visited; the others say what became of them.
     *
     * @param repeated the mail of this week was queued before
     * @param off the user turned the digest or the e-mail channel off
     * @param unknown account does not know the user any more, or he has no address
     * @param failed account or Redis failed for this user
     */
    public record Report(int considered, int queued, int repeated, int off, int unknown, int failed, boolean skipped) {

        static final Report NONE = new Report(0, 0, 0, 0, 0, 0, false);

        /** Catalog did not answer: nobody was visited. */
        static final Report SKIPPED = new Report(0, 0, 0, 0, 0, 0, true);

        /** True when somebody may still be waiting for the mail, so that another run is worth it. */
        public boolean incomplete() {
            return skipped || failed > 0;
        }
    }

    private static final class Tally {
        int considered;
        int queued;
        int repeated;
        int off;
        int unknown;
        int failed;
        String lastFailure = "";

        Report report() {
            return new Report(considered, queued, repeated, off, unknown, failed, false);
        }
    }

    private final TrendingWallpapers trending;
    private final DigestRecipients recipients;
    private final PreferencesStore preferences;
    private final UserDirectory users;
    private final MailComposer composer;
    private final MailQueue queue;
    private final Messages messages;
    private final DigestProperties properties;
    private final Clock clock;

    public DigestJob(
            TrendingWallpapers trending,
            DigestRecipients recipients,
            PreferencesStore preferences,
            UserDirectory users,
            MailComposer composer,
            MailQueue queue,
            Messages messages,
            DigestProperties properties,
            Clock clock) {
        this.trending = trending;
        this.recipients = recipients;
        this.preferences = preferences;
        this.users = users;
        this.composer = composer;
        this.queue = queue;
        this.messages = messages;
        this.properties = properties;
        this.clock = clock;
    }

    /** Makes the mails of this week; the returned report is also logged. */
    public Report run() {
        List<DigestItem> items;
        try {
            items = trending.top(properties.items());
        } catch (AppException e) {
            LOG.warn("the digest is skipped: catalog-service does not answer ({})", e.status());
            return Report.SKIPPED;
        }
        if (items.isEmpty()) {
            LOG.info("the digest is skipped: there are no wallpapers to show");
            return Report.NONE;
        }
        String week = week();
        Map<String, String> lines = new HashMap<>();
        Tally tally = new Tally();
        recipients.forEach(userId -> visit(userId, items, week, lines, tally));
        Report report = tally.report();
        LOG.info(
                "digest {}: {} users, {} mails queued, {} queued before, {} turned off, {} unknown, {} failed {}",
                week,
                report.considered(),
                report.queued(),
                report.repeated(),
                report.off(),
                report.unknown(),
                report.failed(),
                tally.lastFailure);
        return report;
    }

    private void visit(String userId, List<DigestItem> items, String week, Map<String, String> lines, Tally tally) {
        tally.considered++;
        try {
            Optional<Preferences> stored = preferences.find(userId);
            if (stored.isPresent() && !(stored.get().digest() && stored.get().email())) {
                tally.off++;
                return;
            }
            UserInfo user = users.find(userId);
            if (user.email() == null || user.email().isBlank()) {
                tally.unknown++;
                return;
            }
            String chosen = stored.map(Preferences::locale).orElse(user.locale());
            String locale = Recipients.language(chosen);
            String text = lines.computeIfAbsent(locale, language -> render(language, items));
            Map<String, Object> args = Map.of("items", text);
            String id = "eml_" + KEY + "_" + userId + "_" + week;
            MailJob job = composer.compose(id, userId, user.email(), locale, KEY, args, user.displayName(), null);
            if (queue.enqueue(job)) {
                tally.queued++;
            } else {
                tally.repeated++;
            }
        } catch (AppException e) {
            if (e.status() == 404) {
                tally.unknown++;
            } else {
                tally.failed++;
                tally.lastFailure = "(" + e.status() + ")";
            }
        } catch (RuntimeException e) {
            tally.failed++;
            tally.lastFailure = "(" + e.getClass().getSimpleName() + ")";
        }
    }

    private String render(String locale, List<DigestItem> items) {
        List<String> lines = items.stream()
                .map(item -> messages.text(locale, ITEM, Map.of("title", item.title(), "author", item.author())))
                .toList();
        return String.join("\n", lines);
    }

    /** {@code 2026-W52}: the ISO week of today, in UTC. */
    private String week() {
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        int year = today.get(IsoFields.WEEK_BASED_YEAR);
        int week = today.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
        return String.format("%d-W%02d", year, week);
    }
}
