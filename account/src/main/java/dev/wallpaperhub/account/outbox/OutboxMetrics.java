package dev.wallpaperhub.account.outbox;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.Meter;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The three outbox metrics of README section 11, through the OpenTelemetry API (the Java agent provides the SDK and exports them;
 * without it they are no-ops). The units make the Prometheus names: {@code outbox_pending}, {@code outbox_oldest_age_seconds},
 * {@code outbox_publish_failures_total}. The two gauges are read from the table when the metrics are collected, not on every
 * batch, and at most once a second.
 */
public class OutboxMetrics {

    private static final Logger LOG = LoggerFactory.getLogger(OutboxMetrics.class);
    private static final Duration MAX_AGE_OF_SNAPSHOT = Duration.ofSeconds(1);

    record Snapshot(long pending, double oldestAgeSeconds) {}

    private final JdbcClient jdbc;
    private final Clock clock;
    private final LongCounter failures;
    private Snapshot snapshot = new Snapshot(0, 0);
    private Instant takenAt; // null until the first read

    public OutboxMetrics(JdbcClient jdbc, Clock clock) {
        this(jdbc, clock, GlobalOpenTelemetry.get());
    }

    /** What the tests use: the meter comes from {@code openTelemetry} (an SDK with a reader in memory), not from the global one. */
    OutboxMetrics(JdbcClient jdbc, Clock clock, OpenTelemetry openTelemetry) {
        this.jdbc = jdbc;
        this.clock = clock;
        Meter meter = openTelemetry.getMeter("dev.wallpaperhub.account.outbox");
        meter.gaugeBuilder("outbox.pending")
                .ofLongs()
                .setUnit("{event}")
                .setDescription("Events in the outbox that Kafka has not acknowledged yet")
                .buildWithCallback(m -> read(snapshot -> m.record(snapshot.pending())));
        meter.gaugeBuilder("outbox.oldest.age")
                .setUnit("s")
                .setDescription("Age of the oldest unpublished event; 0 when there is none")
                .buildWithCallback(m -> read(snapshot -> m.record(snapshot.oldestAgeSeconds())));
        this.failures = meter.counterBuilder("outbox.publish.failures")
                .setUnit("{failure}")
                .setDescription("Events that the relay failed to publish (each attempt counts)")
                .build();
    }

    void publishFailed(long count) {
        if (count > 0) {
            failures.add(count);
        }
    }

    private void read(Consumer<Snapshot> sink) {
        try {
            sink.accept(snapshot());
        } catch (RuntimeException e) {
            LOG.debug(
                    "outbox gauges: the table cannot be read ({})", e.getClass().getSimpleName());
        }
    }

    synchronized Snapshot snapshot() {
        Instant now = clock.instant();
        if (takenAt == null || Duration.between(takenAt, now).compareTo(MAX_AGE_OF_SNAPSHOT) >= 0) {
            snapshot = query();
            takenAt = now;
        }
        return snapshot;
    }

    /** The one read of the table; the tests replace it. */
    Snapshot query() {
        return jdbc.sql("""
                        select count(*) as pending,
                               coalesce(extract(epoch from (now() - min(created_at))), 0) as oldest
                          from outbox_event
                         where published_at is null
                        """)
                .query((rs, n) -> new Snapshot(rs.getLong("pending"), rs.getDouble("oldest")))
                .single();
    }
}
