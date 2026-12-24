package dev.wallpaperhub.notification.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.notification.mail.FakeMailQueue;
import dev.wallpaperhub.notification.mail.MailJob;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class NotificationMetricsTest {

    private final FakeMailQueue queue = new FakeMailQueue();
    private final RecordedMetrics recorded = new RecordedMetrics(queue);
    private final NotificationMetrics metrics = recorded.metrics();

    private static MailJob job(String id) {
        return new MailJob(id, "u1", "alice@example.org", "S", "B", 1, "welcome", 1_000L);
    }

    @Test
    void everyTryOfAMailIsCountedByTheEventAndTheOutcome() {
        metrics.tried("welcome", false);
        metrics.tried("welcome", false);
        metrics.tried("welcome", true);
        metrics.tried("wallpaper-moderated.REJECTED", true);

        assertThat(recorded.sum("emails.sent"))
                .containsEntry("status=failed,template=welcome", 2L)
                .containsEntry("status=sent,template=welcome", 1L)
                .containsEntry("status=sent,template=wallpaper-moderated.REJECTED", 1L)
                .hasSize(3);
    }

    @Test
    void theOpenConnectionsAreTheOpenedMinusTheClosed() {
        metrics.opened();
        metrics.opened();
        metrics.opened();
        metrics.closed();

        assertThat(recorded.sum("sse.connections.active")).containsEntry("", 2L);
    }

    @Test
    void aBreakerIsReadWhenTheMetricsAreCollected() {
        AtomicInteger smtp = new AtomicInteger(0);
        metrics.watchBreaker("smtp", smtp::get);
        metrics.watchBreaker("http", () -> 2);

        assertThat(recorded.gauge("circuit.breaker.state"))
                .containsEntry("name=smtp", 0L)
                .containsEntry("name=http", 2L);

        smtp.set(1);
        assertThat(recorded.gauge("circuit.breaker.state")).containsEntry("name=smtp", 1L);
    }

    @Test
    void nothingIsReportedForABreakerThatIsNotWatched() {
        assertThat(recorded.gauge("circuit.breaker.state")).isEmpty();
    }

    @Test
    void theLagOfTheConsumerIsReportedPerGroupAndTopic() {
        metrics.consumerLag("notification", "account.user.registered.v1", 4);

        assertThat(recorded.gauge("kafka.consumer.lag"))
                .containsEntry("group=notification,topic=account.user.registered.v1", 4L);
    }

    @Test
    void theQueueIsReadAsPendingAndDeadWhenTheMetricsAreCollected() {
        queue.enqueue(job("eml_1"));
        queue.enqueue(job("eml_2"));
        queue.deadLetter(job("eml_3"), "refused");

        assertThat(recorded.gauge("email.queue.depth"))
                .containsEntry("state=pending", 2L)
                .containsEntry("state=dead", 1L);
    }

    @Test
    void aQueueThatDoesNotAnswerReportsNothingAndBreaksNothingElse() {
        metrics.watchBreaker("smtp", () -> 0);
        queue.down = true;

        assertThat(recorded.gauge("email.queue.depth")).isEmpty();
        assertThat(recorded.gauge("circuit.breaker.state")).containsEntry("name=smtp", 0L);
    }
}
