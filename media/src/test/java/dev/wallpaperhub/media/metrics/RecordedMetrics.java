package dev.wallpaperhub.media.metrics;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.HistogramPointData;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.metrics.data.MetricDataType;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * A {@link MediaMetrics} on a real OpenTelemetry SDK with an in-memory reader, for tests that look at what would be exported. Every read collects again,
 * which also runs the callbacks of the gauges.
 */
public final class RecordedMetrics {

    private final InMemoryMetricReader reader = InMemoryMetricReader.create();
    private final MediaMetrics metrics;

    public RecordedMetrics() {
        SdkMeterProvider provider =
                SdkMeterProvider.builder().registerMetricReader(reader).build();
        this.metrics = new MediaMetrics(
                OpenTelemetrySdk.builder().setMeterProvider(provider).build());
    }

    public MediaMetrics metrics() {
        return metrics;
    }

    public Optional<MetricData> metric(String name) {
        return reader.collectAllMetrics().stream()
                .filter(data -> data.getName().equals(name))
                .findFirst();
    }

    /** The points of a counter or a gauge of longs, by their attributes written as {@code key=value,key=value} (sorted by key; empty for none). */
    public Map<String, Long> longValues(String name) {
        Map<String, Long> values = new TreeMap<>();
        metric(name).ifPresent(data -> {
            List<LongPointData> points = data.getType() == MetricDataType.LONG_SUM
                    ? List.copyOf(data.getLongSumData().getPoints())
                    : List.copyOf(data.getLongGaugeData().getPoints());
            for (LongPointData point : points) {
                values.put(describe(point.getAttributes()), point.getValue());
            }
        });
        return values;
    }

    /** The points of a histogram by their attributes. */
    public Map<String, HistogramPointData> histogram(String name) {
        Map<String, HistogramPointData> values = new TreeMap<>();
        metric(name).ifPresent(data -> {
            for (HistogramPointData point : data.getHistogramData().getPoints()) {
                values.put(describe(point.getAttributes()), point);
            }
        });
        return values;
    }

    private static String describe(Attributes attributes) {
        return attributes.asMap().entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().getKey()))
                .map(entry -> entry.getKey().getKey() + "=" + entry.getValue())
                .collect(Collectors.joining(","));
    }
}
