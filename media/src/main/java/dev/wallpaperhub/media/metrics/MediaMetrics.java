package dev.wallpaperhub.media.metrics;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.metrics.ObservableLongMeasurement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The metrics of media-service named in README section 11 and docs/OBSERVABILITY.md, through the OpenTelemetry API (the Java agent provides the SDK and
 * exports them; without it they are no-ops). The OpenTelemetry names make the Prometheus names the dashboards use:
 * <ul>
 *   <li>{@code uploads} is {@code uploads_total{purpose,status}}: {@code accepted} (a new asset, 202) or {@code rejected} (the file was refused:
 *       too large, not an image of a known format, ...). A replay of an {@code Idempotency-Key} is neither, and a failure of the service itself (503, 500) is
 *       not counted: the HTTP metrics have it;
 *   <li>{@code image_processing} in seconds is {@code image_processing_seconds_*{result}}: from the upload to the end of the processing, for
 *       {@code ready}, {@code rejected} and {@code gave_up} (given up after its attempts; the sweep's rejection of an old {@code PROCESSING} row is not in it);
 *   <li>{@code queue.depth{queue}} is {@code queue_depth}: the jobs waiting in {@code process} (the pictures) and {@code events} (the events that Kafka has not
 *       taken yet);
 *   <li>{@code outbox.pending} is {@code outbox_pending}: media has no outbox table (its schema is the contract's), so this is the same list as
 *       {@code queue_depth{queue="events"}}, shown where the dashboards look for events that wait to be published;
 *   <li>{@code kafka.consumer.lag{group,topic}} is {@code kafka_consumer_lag}: how far the consumer of {@code account.user.deleted.v1} and its retry topics is behind.
 * </ul>
 * Label values come from small fixed sets, never an id. The gauges are read when the metrics are collected; a queue that cannot be read (Redis is away) is left out
 * of that collection.
 */
public class MediaMetrics {

    private static final Logger LOG = LoggerFactory.getLogger(MediaMetrics.class);

    private static final AttributeKey<String> PURPOSE = AttributeKey.stringKey("purpose");
    private static final AttributeKey<String> STATUS = AttributeKey.stringKey("status");
    private static final AttributeKey<String> RESULT = AttributeKey.stringKey("result");
    private static final AttributeKey<String> QUEUE = AttributeKey.stringKey("queue");
    private static final AttributeKey<String> GROUP = AttributeKey.stringKey("group");
    private static final AttributeKey<String> TOPIC = AttributeKey.stringKey("topic");

    /** Seconds: a small picture takes a few hundred milliseconds, a huge one half a minute, one that waited in the queue longer. */
    static final List<Double> PROCESSING_BUCKETS =
            List.of(0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0, 20.0, 30.0, 60.0, 120.0, 300.0);

    private record Lag(String group, String topic) {}

    private final LongCounter uploads;
    private final DoubleHistogram processing;
    private final Map<String, LongSupplier> queues = new ConcurrentHashMap<>();
    private final Map<Lag, Long> lags = new ConcurrentHashMap<>();
    private volatile LongSupplier outbox;

    public MediaMetrics() {
        this(GlobalOpenTelemetry.get());
    }

    public MediaMetrics(OpenTelemetry telemetry) {
        Meter meter = telemetry.getMeter("dev.wallpaperhub.media");
        this.uploads = meter.counterBuilder("uploads")
                .setUnit("{upload}")
                .setDescription("Uploads by purpose and outcome (accepted, rejected)")
                .build();
        this.processing = meter.histogramBuilder("image_processing")
                .setUnit("s")
                .setDescription("From the upload to the end of the processing")
                .setExplicitBucketBoundariesAdvice(PROCESSING_BUCKETS)
                .build();
        meter.gaugeBuilder("queue.depth")
                .ofLongs()
                .setUnit("{job}")
                .setDescription("Jobs waiting in a queue (process, events)")
                .buildWithCallback(this::observeQueues);
        meter.gaugeBuilder("outbox.pending")
                .ofLongs()
                .setUnit("{event}")
                .setDescription("Events that Kafka has not taken yet")
                .buildWithCallback(this::observeOutbox);
        meter.gaugeBuilder("kafka.consumer.lag")
                .ofLongs()
                .setUnit("{message}")
                .setDescription("Messages that the consumer has not processed yet")
                .buildWithCallback(this::observeLags);
    }

    /** A new asset was stored and queued. */
    public void uploadAccepted(String purpose) {
        uploads.add(1, Attributes.of(PURPOSE, purpose, STATUS, "accepted"));
    }

    /** The file was refused (size, format, ...). */
    public void uploadRejected(String purpose) {
        uploads.add(1, Attributes.of(PURPOSE, purpose, STATUS, "rejected"));
    }

    /** {@code result} is {@code ready}, {@code rejected} or {@code gave_up}; {@code seconds} is the time since the upload. */
    public void processed(String result, double seconds) {
        processing.record(Math.max(0, seconds), Attributes.of(RESULT, result));
    }

    /** Reports the depth of a queue under its name; {@code depth} may throw when the queue cannot be read. */
    public void watchQueue(String name, LongSupplier depth) {
        queues.put(name, depth);
    }

    /** Reports the events that wait to be published ({@code outbox_pending}). */
    public void watchOutbox(LongSupplier pending) {
        this.outbox = pending;
    }

    /** The consumer reports how far it is behind on one topic (the sum over its partitions). */
    public void consumerLag(String group, String topic, long messages) {
        lags.put(new Lag(group, topic), Math.max(0, messages));
    }

    private void observeQueues(ObservableLongMeasurement measurement) {
        for (Map.Entry<String, LongSupplier> queue : queues.entrySet()) {
            sample(measurement, queue.getValue(), Attributes.of(QUEUE, queue.getKey()));
        }
    }

    private void observeOutbox(ObservableLongMeasurement measurement) {
        LongSupplier pending = outbox;
        if (pending != null) {
            sample(measurement, pending, Attributes.empty());
        }
    }

    private void observeLags(ObservableLongMeasurement measurement) {
        for (Map.Entry<Lag, Long> lag : lags.entrySet()) {
            Lag key = lag.getKey();
            measurement.record(lag.getValue(), Attributes.of(GROUP, key.group(), TOPIC, key.topic()));
        }
    }

    private static void sample(ObservableLongMeasurement measurement, LongSupplier source, Attributes attributes) {
        try {
            measurement.record(source.getAsLong(), attributes);
        } catch (RuntimeException e) {
            LOG.debug(
                    "a gauge of media-service cannot be read ({})", e.getClass().getSimpleName());
        }
    }
}
