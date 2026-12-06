package dev.wallpaperhub.account.metrics;

import dev.wallpaperhub.platform.kafka.consumer.ConsumerLag;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.metrics.ObservableDoubleMeasurement;
import io.opentelemetry.api.metrics.ObservableLongMeasurement;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The metrics of account-service named in docs/OBSERVABILITY.md, through the OpenTelemetry API (the Java agent provides the SDK and exports
 * them; without it they are no-ops). The OpenTelemetry names make the Prometheus names the dashboards use:
 * <ul>
 *   <li>{@code cache.hit.ratio{cache}} is {@code cache_hit_ratio}: the share (0 to 1) of the recent reads that found a usable entry. A read that
 *       could not ask Redis (it is away) is a miss: the ratio is what the cache really saves. Nothing is exported before the first read;
 *   <li>{@code circuit.breaker.state{name}} is {@code circuit_breaker_state}: 0 closed, 1 half open, 2 open, for {@code keycloak} and {@code media};
 *   <li>{@code kafka.consumer.lag{group,topic}} is {@code kafka_consumer_lag}: how far the consumer of the media events is behind
 *       ({@link ConsumerLag}).
 * </ul>
 * (The {@code outbox_*} gauges are in {@code OutboxMetrics}.) Label values come from small fixed sets, never an id.
 */
@Component
public class AccountMetrics {

    private static final AttributeKey<String> CACHE = AttributeKey.stringKey("cache");
    private static final AttributeKey<String> NAME = AttributeKey.stringKey("name");

    /** After this many reads the counts are halved, so that the ratio follows the last few thousand reads and not the whole life of the service. */
    static final long WINDOW = 10_000;

    /** The reads of one cache: how many found an entry, of how many. */
    private static final class Reads {
        private long hits;
        private long total;

        synchronized void add(boolean hit) {
            if (total >= WINDOW) {
                hits /= 2;
                total /= 2;
            }
            total++;
            if (hit) {
                hits++;
            }
        }

        /** The share of hits, or a negative number when nothing was read yet. */
        synchronized double ratio() {
            return total == 0 ? -1 : (double) hits / total;
        }
    }

    private final Map<String, Reads> caches = new ConcurrentHashMap<>();
    private final Map<String, IntSupplier> breakers = new ConcurrentHashMap<>();
    private final ConsumerLag lags;

    @Autowired
    public AccountMetrics() {
        this(GlobalOpenTelemetry.get());
    }

    public AccountMetrics(OpenTelemetry telemetry) {
        Meter meter = telemetry.getMeter("dev.wallpaperhub.account");
        meter.gaugeBuilder("cache.hit.ratio")
                .setUnit("{ratio}")
                .setDescription("Share of the recent reads of a cache that found an entry (0 to 1)")
                .buildWithCallback(this::observeCaches);
        meter.gaugeBuilder("circuit.breaker.state")
                .ofLongs()
                .setUnit("{state}")
                .setDescription("State of a circuit breaker: 0 closed, 1 half open, 2 open")
                .buildWithCallback(this::observeBreakers);
        this.lags = new ConsumerLag(meter);
    }

    /** One read of the cache {@code cache}: {@code hit} when it found a usable entry. */
    public void cacheRead(String cache, boolean hit) {
        caches.computeIfAbsent(cache, name -> new Reads()).add(hit);
    }

    /** Reports the state of a circuit breaker under its name (see {@code CircuitBreaker#state()}). */
    public void watchBreaker(String name, IntSupplier state) {
        breakers.put(name, state);
    }

    /** The consumer reports how far it is behind on one topic (the sum over its partitions). */
    public void consumerLag(String group, String topic, long messages) {
        lags.lag(group, topic, messages);
    }

    private void observeCaches(ObservableDoubleMeasurement measurement) {
        for (Map.Entry<String, Reads> cache : caches.entrySet()) {
            double ratio = cache.getValue().ratio();
            if (ratio >= 0) {
                measurement.record(ratio, Attributes.of(CACHE, cache.getKey()));
            }
        }
    }

    private void observeBreakers(ObservableLongMeasurement measurement) {
        for (Map.Entry<String, IntSupplier> breaker : breakers.entrySet()) {
            measurement.record(breaker.getValue().getAsInt(), Attributes.of(NAME, breaker.getKey()));
        }
    }
}
