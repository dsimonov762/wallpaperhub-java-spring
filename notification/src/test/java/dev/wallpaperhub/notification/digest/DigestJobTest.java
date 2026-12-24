package dev.wallpaperhub.notification.digest;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.account.FakeUserDirectory;
import dev.wallpaperhub.notification.account.UserInfo;
import dev.wallpaperhub.notification.mail.FakeMailQueue;
import dev.wallpaperhub.notification.mail.MailComposer;
import dev.wallpaperhub.notification.mail.MailJob;
import dev.wallpaperhub.notification.preferences.FakePreferencesStore;
import dev.wallpaperhub.notification.preferences.Preferences;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.problem.AppException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The digest with every neighbour replaced: who gets a mail, in which language, and what is left out. */
class DigestJobTest {

    private static final String CAROL = "00000000-0000-4000-8000-0000000000c3";
    private static final String WEEK = "2026-W49";
    private static final List<DigestItem> ITEMS =
            List.of(new DigestItem("Misty Pines", "Alice"), new DigestItem("Blaue Stunde", "Bob"));

    private final Messages messages = Messages.load(JsonMapper.builder().build());
    private final FakeMailQueue queue = new FakeMailQueue();
    private final FakeUserDirectory users = new FakeUserDirectory();
    private final FakePreferencesStore preferences = new FakePreferencesStore();
    private final List<String> visited = new ArrayList<>();
    private final List<String> everyone = new ArrayList<>();
    private List<DigestItem> shown = ITEMS;
    private boolean catalogDown;
    private int asked;

    private final DigestJob job = new DigestJob(
            count -> {
                asked = count;
                if (catalogDown) {
                    throw AppException.dependencyDown("catalog");
                }
                return shown;
            },
            action -> everyone.forEach(visit -> {
                visited.add(visit);
                action.accept(visit);
            }),
            preferences,
            users,
            new MailComposer(messages, Fixtures.clock()),
            queue,
            messages,
            new DigestProperties(true, "0 0 9 * * MON", "UTC", 5, Duration.ofHours(1)),
            Fixtures.clock());

    private String line(String locale, String title, String author) {
        return messages.text(locale, "notification.digest.item", Map.of("title", title, "author", author));
    }

    private void know(String id, String locale) {
        users.with(id, locale);
        everyone.add(id);
    }

    @Test
    void everyUserGetsOneMailInHisLanguageWithTheWallpapers() {
        know(Fixtures.ALICE, "de");
        know(Fixtures.BOB, "en");

        DigestJob.Report report = job.run();

        assertThat(report.queued()).isEqualTo(2);
        assertThat(asked).isEqualTo(5);
        MailJob alice = queue.waiting.get("eml_digest_" + Fixtures.ALICE + "_" + WEEK);
        assertThat(alice.to()).isEqualTo(Fixtures.ALICE + "@example.org");
        assertThat(alice.template()).isEqualTo("digest");
        assertThat(alice.subject()).isEqualTo(messages.text("de", "notification.digest.email-subject", Map.of()));
        String german = line("de", "Misty Pines", "Alice") + "\n" + line("de", "Blaue Stunde", "Bob");
        assertThat(alice.body()).contains(german);
        MailJob bob = queue.waiting.get("eml_digest_" + Fixtures.BOB + "_" + WEEK);
        String english = line("en", "Misty Pines", "Alice") + "\n" + line("en", "Blaue Stunde", "Bob");
        assertThat(bob.body()).contains(english);
    }

    @Test
    void theLanguageTheUserChoseWinsOverTheOneOfTheProfile() {
        know(Fixtures.BOB, "en");
        preferences.stored.put(Fixtures.BOB, new Preferences("es", true, true, true, 1));

        job.run();

        MailJob bob = queue.waiting.get("eml_digest_" + Fixtures.BOB + "_" + WEEK);
        assertThat(bob.subject()).isEqualTo(messages.text("es", "notification.digest.email-subject", Map.of()));
    }

    @Test
    void aUserWhoTurnedTheDigestOrTheMailChannelOffGetsNothing() {
        know(Fixtures.ALICE, "en");
        know(Fixtures.BOB, "en");
        know(CAROL, "en");
        preferences.stored.put(Fixtures.ALICE, new Preferences("en", true, true, false, 1));
        preferences.stored.put(Fixtures.BOB, new Preferences("en", false, true, true, 1));

        DigestJob.Report report = job.run();

        assertThat(report.off()).isEqualTo(2);
        assertThat(report.queued()).isEqualTo(1);
        assertThat(queue.waiting).containsOnlyKeys("eml_digest_" + CAROL + "_" + WEEK);
    }

    @Test
    void aSecondRunInTheSameWeekQueuesNothingAgain() {
        know(Fixtures.ALICE, "en");
        know(Fixtures.BOB, "en");
        job.run();

        DigestJob.Report again = job.run();

        assertThat(again.queued()).isZero();
        assertThat(again.repeated()).isEqualTo(2);
        assertThat(queue.waiting).hasSize(2);
    }

    @Test
    void aUserThatAccountDoesNotKnowIsCountedAndTheRunGoesOn() {
        everyone.add(CAROL);
        know(Fixtures.ALICE, "en");

        DigestJob.Report report = job.run();

        assertThat(report.unknown()).isEqualTo(1);
        assertThat(report.queued()).isEqualTo(1);
    }

    @Test
    void anAccountThatDoesNotAnswerFailsTheUsersAndNotTheRun() {
        know(Fixtures.ALICE, "en");
        know(Fixtures.BOB, "en");
        users.down = true;

        DigestJob.Report report = job.run();

        assertThat(report.failed()).isEqualTo(2);
        assertThat(report.incomplete()).isTrue();
        assertThat(report.considered()).isEqualTo(2);
        assertThat(queue.waiting).isEmpty();
    }

    @Test
    void aQueueThatDoesNotAnswerFailsTheUsersAndNotTheRun() {
        know(Fixtures.ALICE, "en");
        queue.down = true;

        DigestJob.Report report = job.run();

        assertThat(report.failed()).isEqualTo(1);
    }

    @Test
    void aUserWithoutAnAddressGetsNothing() {
        everyone.add(CAROL);
        users.users.put(CAROL, new UserInfo(CAROL, "Carol", "", "en"));

        DigestJob.Report report = job.run();

        assertThat(report.unknown()).isEqualTo(1);
        assertThat(queue.waiting).isEmpty();
    }

    @Test
    void withoutCatalogTheWholeDigestIsSkippedAndNoUserIsEvenVisited() {
        know(Fixtures.ALICE, "en");
        catalogDown = true;

        DigestJob.Report report = job.run();

        assertThat(report.considered()).isZero();
        assertThat(report.incomplete()).isTrue();
        assertThat(visited).isEmpty();
        assertThat(queue.waiting).isEmpty();
    }

    @Test
    void withNoWallpapersToShowThereIsNoDigest() {
        know(Fixtures.ALICE, "en");
        shown = List.of();

        DigestJob.Report report = job.run();

        assertThat(report.considered()).isZero();
        assertThat(report.incomplete()).isFalse();
        assertThat(queue.waiting).isEmpty();
    }
}
