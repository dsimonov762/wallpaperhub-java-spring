package dev.wallpaperhub.catalog.metrics;

import dev.wallpaperhub.platform.kafka.consumer.ConsumerLag;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.metrics.ObservableLongMeasurement;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The metrics of catalog-service named in docs/OBSERVABILITY.md, through the OpenTelemetry API (the Java agent provides the SDK and exports
 * them; without it they are no-ops). The OpenTelemetry names make the Prometheus names the dashboards use:
 * <ul>
 *   <li>{@code circuit.breaker.state{name}} is {@code circuit_breaker_state}: 0 closed, 1 half open, 2 open, for {@code elasticsearch} (the
 *       searches), {@code elasticsearch-index} (the writes of the index), {@code account}, {@code media} and {@code keycloak};
 *   <li>{@code kafka.consumer.lag{group,topic}} is {@code kafka_consumer_lag}: how far the consumer of the media and account events is behind
 *       ({@link ConsumerLag}).
 * </ul>
 * There is no {@code cache_hit_ratio}: catalog has no cache of its own (the lists and the wallpapers are read from MongoDB). Label values come
 * from small fixed sets, never an id.
 */
@Component
public class CatalogMetrics {

    private static final AttributeKey<String> NAME = AttributeKey.stringKey("name");

    private final Map<String, IntSupplier> breakers = new ConcurrentHashMap<>();
    private final ConsumerLag lags;

    @Autowired
    public CatalogMetrics() {
        this(GlobalOpenTelemetry.get());
    }

    public CatalogMetrics(OpenTelemetry telemetry) {
        Meter meter = telemetry.getMeter("dev.wallpaperhub.catalog");
        meter.gaugeBuilder("circuit.breaker.state")
                .ofLongs()
                .setUnit("{state}")
                .setDescription("State of a circuit breaker: 0 closed, 1 half open, 2 open")
                .buildWithCallback(this::observeBreakers);
        this.lags = new ConsumerLag(meter);
    }

    /** Reports the state of a circuit breaker under its name (see {@code CircuitBreaker#state()}). */
    public void watchBreaker(String name, IntSupplier state) {
        breakers.put(name, state);
    }

    /** The consumer reports how far it is behind on one topic (the sum over its partitions). */
    public void consumerLag(String group, String topic, long messages) {
        lags.lag(group, topic, messages);
    }

    private void observeBreakers(ObservableLongMeasurement measurement) {
        for (Map.Entry<String, IntSupplier> breaker : breakers.entrySet()) {
            measurement.record(breaker.getValue().getAsInt(), Attributes.of(NAME, breaker.getKey()));
        }
    }
}
