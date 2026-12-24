package dev.wallpaperhub.notification.mail;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** The order of the providers, the breakers and what a failure of each kind does. */
class FailoverMailSenderTest {

    private static final MailJob JOB = new MailJob("eml_1", "u1", "alice@example.org", "S", "B", 1, "welcome", 0);

    /** A provider that a test controls: what it does next, and how often it was asked. */
    private static final class Fake implements MailSender {
        private RuntimeException failure;
        private final List<MailJob> asked = new ArrayList<>();

        @Override
        public void send(MailJob job) {
            asked.add(job);
            if (failure != null) {
                throw failure;
            }
        }
    }

    private final AtomicLong nanos = new AtomicLong();
    private final Fake first = new Fake();
    private final Fake second = new Fake();
    private final FailoverMailSender sender = new FailoverMailSender(providers());

    private List<FailoverMailSender.Provider> providers() {
        return List.of(provider("smtp", first), provider("http", second));
    }

    private FailoverMailSender.Provider provider(String name, MailSender fake) {
        CircuitBreaker breaker = new CircuitBreaker(3, Duration.ofSeconds(30), nanos::get);
        return new FailoverMailSender.Provider(name, fake, breaker);
    }

    private MailFailure failure() {
        try {
            sender.send(JOB);
        } catch (MailFailure e) {
            return e;
        }
        throw new AssertionError("the mail was taken");
    }

    @Test
    void theFirstProviderTakesTheMailAndTheSecondIsNotAsked() {
        sender.send(JOB);

        assertThat(first.asked).containsExactly(JOB);
        assertThat(second.asked).isEmpty();
    }

    @Test
    void aFirstProviderThatCannotBeReachedPassesTheMailOn() {
        first.failure = new MailFailure("down", true, null);

        sender.send(JOB);

        assertThat(first.asked).hasSize(1);
        assertThat(second.asked).containsExactly(JOB);
    }

    @Test
    void anUnexpectedErrorOfTheFirstProviderPassesTheMailOnToo() {
        first.failure = new IllegalStateException("boom");

        sender.send(JOB);

        assertThat(second.asked).hasSize(1);
    }

    @Test
    void aMailTheFirstProviderRefusesForGoodIsNotPassedOn() {
        first.failure = new MailFailure("refused", false, null);

        MailFailure failure = failure();

        assertThat(failure.retryable()).isFalse();
        assertThat(second.asked).isEmpty();
    }

    @Test
    void whenNoProviderTakesTheMailTheFailureCanPassAndKeepsTheLongestWait() {
        first.failure = new MailFailure("busy", true, Duration.ofSeconds(60), null);
        second.failure = new MailFailure("busy too", true, Duration.ofSeconds(20), null);

        MailFailure failure = failure();

        assertThat(failure.retryable()).isTrue();
        assertThat(failure.retryAfter()).isEqualTo(Duration.ofSeconds(60));
        assertThat(failure.getMessage()).doesNotContain("alice@example.org");
    }

    @Test
    void aProviderThatFailedThreeTimesInARowIsNotAskedAnyMore() {
        first.failure = new MailFailure("down", true, null);
        for (int i = 0; i < 3; i++) {
            sender.send(JOB);
        }

        sender.send(JOB);

        assertThat(first.asked).hasSize(3);
        assertThat(second.asked).hasSize(4);
    }

    @Test
    void afterTheOpenTimeOneTrialDecidesAndASuccessClosesTheBreaker() {
        first.failure = new MailFailure("down", true, null);
        for (int i = 0; i < 4; i++) {
            sender.send(JOB);
        }
        first.failure = null;
        nanos.addAndGet(Duration.ofSeconds(31).toNanos());

        sender.send(JOB);
        sender.send(JOB);

        assertThat(first.asked).hasSize(5);
        assertThat(second.asked).hasSize(4);
    }

    @Test
    void aTrialThatFailsOpensTheBreakerAgain() {
        first.failure = new MailFailure("down", true, null);
        for (int i = 0; i < 3; i++) {
            sender.send(JOB);
        }
        nanos.addAndGet(Duration.ofSeconds(31).toNanos());

        sender.send(JOB);
        sender.send(JOB);

        assertThat(first.asked).hasSize(4);
        assertThat(second.asked).hasSize(5);
    }

    @Test
    void whenEveryBreakerIsOpenNothingIsAskedAndTheFailureCanPass() {
        first.failure = new MailFailure("down", true, null);
        second.failure = new MailFailure("down", true, null);
        for (int i = 0; i < 3; i++) {
            failure();
        }

        MailFailure failure = failure();

        assertThat(failure.retryable()).isTrue();
        assertThat(failure.getMessage()).contains("breakers are open");
        assertThat(first.asked).hasSize(3);
        assertThat(second.asked).hasSize(3);
    }

    @Test
    void aRefusalForGoodDoesNotCountAgainstTheProvider() {
        first.failure = new MailFailure("refused", false, null);
        for (int i = 0; i < 5; i++) {
            failure();
        }
        first.failure = null;

        sender.send(JOB);

        assertThat(first.asked).hasSize(6);
        assertThat(second.asked).isEmpty();
    }
}
