package dev.wallpaperhub.platform.kafka.consumer;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.metrics.ObservableLongMeasurement;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The {@code kafka_consumer_lag{group,topic}} gauge of docs/OBSERVABILITY.md, fed by a {@link RetryingConsumer}: the latest lag it reported for each
 * group and topic (the OpenTelemetry name {@code kafka.consumer.lag} makes the Prometheus name). The value is read when the metrics are collected;
 * it is never negative.
 */
public final class ConsumerLag implements LagListener {

    private static final AttributeKey<String> GROUP = AttributeKey.stringKey("group");
    private static final AttributeKey<String> TOPIC = AttributeKey.stringKey("topic");

    private record Key(String group, String topic) {}

    private final Map<Key, Long> lags = new ConcurrentHashMap<>();

    /** Registers the gauge on the meter of the service. */
    public ConsumerLag(Meter meter) {
        meter.gaugeBuilder("kafka.consumer.lag")
                .ofLongs()
                .setUnit("{message}")
                .setDescription("Messages that the consumer has not processed yet")
                .buildWithCallback(this::observe);
    }

    @Override
    public void lag(String group, String topic, long messages) {
        lags.put(new Key(group, topic), Math.max(0, messages));
    }

    private void observe(ObservableLongMeasurement measurement) {
        for (Map.Entry<Key, Long> lag : lags.entrySet()) {
            Key key = lag.getKey();
            measurement.record(lag.getValue(), Attributes.of(GROUP, key.group(), TOPIC, key.topic()));
        }
    }
}
