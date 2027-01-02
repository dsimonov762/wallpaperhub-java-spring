package dev.wallpaperhub.account.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.DoublePointData;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The three outbox metrics as an exporter would see them, with the table replaced by a stub. */
class OutboxMetricsTest {

    private final InMemoryMetricReader reader = InMemoryMetricReader.create();
    private final TestClock clock = new TestClock();
    private Stubbed metrics;

    /** A clock that only moves when the test says so. */
    private static final class TestClock extends Clock {

        private Instant now = Instant.parse("2027-01-02T10:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** The metrics with {@link #query()} in place of the table. */
    private static final class Stubbed extends OutboxMetrics {

        private Snapshot next = new Snapshot(0, 0);
        private RuntimeException failure;
        private int queries;

        Stubbed(Clock clock, OpenTelemetry openTelemetry) {
            super(null, clock, openTelemetry);
        }

        @Override
        Snapshot query() {
            queries++;
            if (failure != null) {
                throw failure;
            }
            return next;
        }
    }

    @BeforeEach
    void setUp() {
        SdkMeterProvider provider =
                SdkMeterProvider.builder().registerMetricReader(reader).build();
        metrics = new Stubbed(
                clock, OpenTelemetrySdk.builder().setMeterProvider(provider).build());
    }

    private List<Long> longGauge(String name) {
        return reader.collectAllMetrics().stream()
                .filter(data -> data.getName().equals(name))
                .flatMap(data -> data.getLongGaugeData().getPoints().stream())
                .map(LongPointData::getValue)
                .toList();
    }

    private List<Double> doubleGauge(String name) {
        return reader.collectAllMetrics().stream()
                .filter(data -> data.getName().equals(name))
                .flatMap(data -> data.getDoubleGaugeData().getPoints().stream())
                .map(DoublePointData::getValue)
                .toList();
    }

    private long failuresCounted() {
        return reader.collectAllMetrics().stream()
                .filter(data -> data.getName().equals("outbox.publish.failures"))
                .map(MetricData::getLongSumData)
                .flatMap(sum -> sum.getPoints().stream())
                .mapToLong(LongPointData::getValue)
                .sum();
    }

    @Test
    void thePendingCountAndTheAgeOfTheOldestEventAreReadFromTheTable() {
        metrics.next = new OutboxMetrics.Snapshot(4, 12.5);

        assertThat(longGauge("outbox.pending")).containsExactly(4L);
        assertThat(doubleGauge("outbox.oldest.age")).containsExactly(12.5);
    }

    @Test
    void oneReadOfTheTableServesEverythingWithinASecond() {
        metrics.next = new OutboxMetrics.Snapshot(1, 0);
        longGauge("outbox.pending");
        doubleGauge("outbox.oldest.age");
        assertThat(metrics.queries).isEqualTo(1);

        clock.advance(Duration.ofMillis(999));
        metrics.next = new OutboxMetrics.Snapshot(2, 0);

        assertThat(longGauge("outbox.pending")).containsExactly(1L);
        assertThat(metrics.queries).isEqualTo(1);
    }

    @Test
    void aSecondLaterTheTableIsReadAgain() {
        metrics.next = new OutboxMetrics.Snapshot(1, 0);
        assertThat(longGauge("outbox.pending")).containsExactly(1L);

        clock.advance(Duration.ofSeconds(1));
        metrics.next = new OutboxMetrics.Snapshot(2, 0);

        assertThat(longGauge("outbox.pending")).containsExactly(2L);
    }

    @Test
    void aTableThatCannotBeReadGivesNoPointsAndIsTriedAgainAtTheNextCollection() {
        metrics.failure = new IllegalStateException("database is down");

        assertThat(longGauge("outbox.pending")).isEmpty();
        assertThat(doubleGauge("outbox.oldest.age")).isEmpty();

        metrics.failure = null;
        metrics.next = new OutboxMetrics.Snapshot(3, 7);

        assertThat(longGauge("outbox.pending")).containsExactly(3L);
        assertThat(doubleGauge("outbox.oldest.age")).containsExactly(7.0);
    }

    @Test
    void everyFailedPublishIsCounted() {
        metrics.publishFailed(3);
        metrics.publishFailed(2);

        assertThat(failuresCounted()).isEqualTo(5);
    }

    @Test
    void zeroAndNegativeCountsAddNothing() {
        metrics.publishFailed(1);

        metrics.publishFailed(0);
        metrics.publishFailed(-4);

        assertThat(failuresCounted()).isEqualTo(1);
    }
}
