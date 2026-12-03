package dev.wallpaperhub.media.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.sdk.metrics.data.HistogramPointData;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What {@link MediaMetrics} exports, read from a real SDK: the names, units, labels and values the dashboards are written against. */
class MediaMetricsTest {

    private final RecordedMetrics recorded = new RecordedMetrics();
    private final MediaMetrics metrics = recorded.metrics();

    @Test
    void uploadsAreCountedByPurposeAndOutcome() {
        metrics.uploadAccepted("WALLPAPER");
        metrics.uploadAccepted("WALLPAPER");
        metrics.uploadRejected("AVATAR");

        assertThat(recorded.longValues("uploads"))
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of("purpose=WALLPAPER,status=accepted", 2L, "purpose=AVATAR,status=rejected", 1L));
        assertThat(recorded.metric("uploads"))
                .get()
                .satisfies(data -> assertThat(data.getUnit()).isEqualTo("{upload}"));
    }

    @Test
    void processingTimeIsAHistogramInSecondsWithBucketsForSeconds() {
        metrics.processed("ready", 1.5);
        metrics.processed("ready", 12.0);
        metrics.processed("rejected", 0.2);

        Map<String, HistogramPointData> points = recorded.histogram("image_processing");
        assertThat(points.keySet()).containsExactlyInAnyOrder("result=ready", "result=rejected");
        assertThat(points.get("result=ready").getCount()).isEqualTo(2);
        assertThat(points.get("result=ready").getSum()).isEqualTo(13.5);
        assertThat(points.get("result=ready").getBoundaries()).isEqualTo(MediaMetrics.PROCESSING_BUCKETS);
        assertThat(recorded.metric("image_processing"))
                .get()
                .satisfies(data -> assertThat(data.getUnit()).isEqualTo("s"));
    }

    @Test
    void aNegativeDurationIsRecordedAsZero() {
        metrics.processed("ready", -3.0);

        assertThat(recorded.histogram("image_processing").get("result=ready").getSum())
                .isZero();
    }

    @Test
    void queueDepthIsReadWhenTheMetricsAreCollected() {
        long[] process = {3};
        metrics.watchQueue("process", () -> process[0]);
        metrics.watchQueue("events", () -> 0);

        assertThat(recorded.longValues("queue.depth"))
                .containsExactlyInAnyOrderEntriesOf(Map.of("queue=process", 3L, "queue=events", 0L));

        process[0] = 7;
        assertThat(recorded.longValues("queue.depth")).containsEntry("queue=process", 7L);
    }

    @Test
    void aQueueThatCannotBeReadIsLeftOutAndTheOthersStay() {
        metrics.watchQueue("process", () -> {
            throw new IllegalStateException("redis is away");
        });
        metrics.watchQueue("events", () -> 2);

        assertThat(recorded.longValues("queue.depth")).containsExactly(Map.entry("queue=events", 2L));
    }

    @Test
    void theEventsThatWaitAreAlsoReportedAsTheOutbox() {
        assertThat(recorded.longValues("outbox.pending")).isEmpty(); // nothing watched yet

        metrics.watchOutbox(() -> 5);

        assertThat(recorded.longValues("outbox.pending")).containsExactly(Map.entry("", 5L));
    }

    @Test
    void theLagOfTheConsumerIsReportedPerGroupAndTopic() {
        metrics.consumerLag("media", "account.user.deleted.v1", 4);
        metrics.consumerLag("media", "account.user.deleted.v1.retry.1", 0);
        metrics.consumerLag("media", "account.user.deleted.v1", 2); // the latest value wins
        metrics.consumerLag("media", "account.user.deleted.v1.retry.2", -1); // never negative

        Map<String, Long> lag = recorded.longValues("kafka.consumer.lag");
        assertThat(lag).hasSize(3);
        assertThat(lag).containsEntry("group=media,topic=account.user.deleted.v1", 2L);
        assertThat(lag).containsEntry("group=media,topic=account.user.deleted.v1.retry.1", 0L);
        assertThat(lag).containsEntry("group=media,topic=account.user.deleted.v1.retry.2", 0L);
    }
}
