package dev.wallpaperhub.notification.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the worker does with a job, by the verdict of the sender; the scheduler is a mock, a test calls {@code tick} itself. */
class MailWorkerTest {

    private static final MailProperties PROPERTIES = new MailProperties(
            true,
            "smtp",
            "",
            "no-reply@wallpaperhub.local",
            new MailProperties.Smtp("localhost", 1025, "", "", Duration.ofSeconds(2), Duration.ofSeconds(5)),
            new MailProperties.Http("http://localhost/mail", "key", Duration.ofSeconds(2), Duration.ofSeconds(5)),
            Duration.ofMillis(500),
            10,
            Duration.ofSeconds(60),
            Duration.ofHours(24),
            Duration.ofSeconds(10),
            Duration.ofMinutes(15),
            5,
            Duration.ofSeconds(30));

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-01T10:00:00Z"));
    private final FakeMailQueue queue = new FakeMailQueue();
    private final List<MailJob> sent = new ArrayList<>();
    private final List<String> tries = new ArrayList<>();
    private RuntimeException failure;
    private MailWorker worker;

    @BeforeEach
    void setUp() {
        MailSender sender = job -> {
            if (failure != null) {
                throw failure;
            }
            sent.add(job);
        };
        worker = worker(queue, sender, (template, ok) -> tries.add(template + ":" + (ok ? "sent" : "failed")));
    }

    private MailWorker worker(MailQueue from, MailSender sender, MailObserver observer) {
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        return new MailWorker(from, sender, PROPERTIES, scheduler, clock, observer);
    }

    private MailJob job(String id) {
        return new MailJob(id, "u1", "alice@example.org", "Subject", "Body", 1, "welcome", clock.millis());
    }

    private MailJob jobMadeAgo(String id, int attempt, Duration age) {
        long made = clock.millis() - age.toMillis();
        return new MailJob(id, "u1", "alice@example.org", "Subject", "Body", attempt, "welcome", made);
    }

    @Test
    void aMailThatIsSentIsDone() {
        queue.enqueue(job("eml_1"));

        worker.tick();

        assertThat(sent).extracting(MailJob::id).containsExactly("eml_1");
        assertThat(queue.done).extracting(MailJob::id).containsExactly("eml_1");
        assertThat(queue.waiting).isEmpty();
    }

    @Test
    void aProviderThatDoesNotAnswerMakesATryLaterWithOneAttemptMore() {
        queue.enqueue(job("eml_1"));
        failure = new MailFailure("down", true, null);

        worker.tick();

        assertThat(queue.waiting.get("eml_1").attempt()).isEqualTo(2);
        assertThat(queue.delays.get("eml_1")).isEqualTo(Duration.ofSeconds(10));
        assertThat(queue.dead).isEmpty();
    }

    @Test
    void aWaitThatTheProviderAsksForWinsWhenItIsLonger() {
        queue.enqueue(job("eml_1"));
        failure = new MailFailure("busy", true, Duration.ofSeconds(90), null);

        worker.tick();

        assertThat(queue.delays.get("eml_1")).isEqualTo(Duration.ofSeconds(90));
    }

    @Test
    void aWaitThatTheProviderAsksForLosesWhenTheBackoffIsLonger() {
        queue.enqueue(job("eml_1"));
        failure = new MailFailure("busy", true, Duration.ofSeconds(3), null);

        worker.tick();

        assertThat(queue.delays.get("eml_1")).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void theWaitDoublesWithEveryAttempt() {
        assertThat(worker.delay(1)).isEqualTo(Duration.ofSeconds(10));
        assertThat(worker.delay(2)).isEqualTo(Duration.ofSeconds(20));
        assertThat(worker.delay(3)).isEqualTo(Duration.ofSeconds(40));
    }

    @Test
    void theWaitIsNeverLongerThanTheLimit() {
        assertThat(worker.delay(7)).isEqualTo(Duration.ofSeconds(640));
        assertThat(worker.delay(8)).isEqualTo(Duration.ofMinutes(15));
        assertThat(worker.delay(40)).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    void aMailThatFailedManyTimesIsStillTriedWhileItIsYoungerThanTheLimit() {
        queue.enqueue(jobMadeAgo("eml_1", 80, Duration.ofHours(23)));
        failure = new MailFailure("down", true, null);

        worker.tick();

        assertThat(queue.waiting.get("eml_1").attempt()).isEqualTo(81);
        assertThat(queue.delays.get("eml_1")).isEqualTo(Duration.ofMinutes(15));
        assertThat(queue.dead).isEmpty();
    }

    @Test
    void aMailThatIsTooOldGoesToTheDeadLetterListWithTheAge() {
        queue.enqueue(jobMadeAgo("eml_1", 90, Duration.ofHours(24)));
        failure = new MailFailure("down", true, null);

        worker.tick();

        assertThat(queue.dead).containsOnlyKeys("eml_1");
        assertThat(queue.dead.get("eml_1")).startsWith("gave up after 24 h").contains("down");
        assertThat(queue.waiting).isEmpty();
    }

    @Test
    void aMailFromBeforeTheCreationTimeWasKeptIsTreatedAsNew() {
        queue.enqueue(new MailJob("eml_1", "u1", "alice@example.org", "Subject", "Body", 2, null, 0));
        failure = new MailFailure("down", true, null);

        worker.tick();

        assertThat(queue.waiting.get("eml_1").attempt()).isEqualTo(3);
        assertThat(queue.dead).isEmpty();
        assertThat(tries).containsExactly("unknown:failed");
    }

    @Test
    void everyTryIsToldToTheObserverWithTheTemplate() {
        queue.enqueue(job("eml_1"));
        failure = new MailFailure("down", true, null);
        worker.tick();
        failure = null;
        clock.advance(Duration.ofMinutes(1));
        queue.delays.clear();

        worker.tick();

        assertThat(tries).containsExactly("welcome:failed", "welcome:sent");
    }

    @Test
    void anObserverThatThrowsChangesNothingForTheMail() {
        MailObserver broken = (template, ok) -> {
            throw new IllegalStateException("metrics are down");
        };
        MailWorker other = worker(queue, sent::add, broken);
        queue.enqueue(job("eml_1"));

        other.tick();

        assertThat(queue.done).extracting(MailJob::id).containsExactly("eml_1");
    }

    @Test
    void aMailThatNoTryCanSendGoesThereAtOnce() {
        queue.enqueue(job("eml_1"));
        failure = new MailFailure("refused", false, null);

        worker.tick();

        assertThat(queue.dead).containsEntry("eml_1", "refused");
        assertThat(queue.delays).isEmpty();
    }

    @Test
    void aFailureOfAnotherKindIsTriedAgain() {
        queue.enqueue(job("eml_1"));
        failure = new IllegalStateException("boom with alice@example.org inside");

        worker.tick();

        assertThat(queue.waiting.get("eml_1").attempt()).isEqualTo(2);
    }

    @Test
    void aQueueThatDoesNotAnswerIsNotAnError() {
        queue.down = true;

        worker.tick();

        assertThat(sent).isEmpty();
    }

    @Test
    void aFailureToMarkAMailDoneIsNoError() {
        MailQueue flaky = new FakeMailQueue() {
            @Override
            public void done(MailJob job) {
                throw new IllegalStateException("redis is down");
            }
        };
        flaky.enqueue(job("eml_2"));
        MailWorker other = worker(flaky, sent::add, MailObserver.NONE);

        other.tick();

        assertThat(sent).extracting(MailJob::id).containsExactly("eml_2");
    }

    @Test
    void theJobsOfOneLookAreAtMostTheBatch() {
        for (int i = 0; i < 25; i++) {
            queue.enqueue(job("eml_" + i));
        }

        worker.tick();

        assertThat(sent).hasSize(10);
    }
}
