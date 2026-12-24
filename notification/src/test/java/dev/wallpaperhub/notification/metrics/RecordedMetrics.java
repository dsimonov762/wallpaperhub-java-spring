package dev.wallpaperhub.notification.metrics;

import dev.wallpaperhub.notification.mail.MailQueue;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * A {@link NotificationMetrics} on a real OpenTelemetry SDK with an in-memory reader, for tests that look at what would be exported. Every
 * read collects again, which also runs the callbacks of the gauges.
 */
final class RecordedMetrics {

    private final InMemoryMetricReader reader = InMemoryMetricReader.create();
    private final NotificationMetrics metrics;

    RecordedMetrics(MailQueue queue) {
        SdkMeterProvider provider =
                SdkMeterProvider.builder().registerMetricReader(reader).build();
        this.metrics = new NotificationMetrics(
                OpenTelemetrySdk.builder().setMeterProvider(provider).build(), queue);
    }

    NotificationMetrics metrics() {
        return metrics;
    }

    /** The points of a gauge of longs, by their attributes written as {@code key=value,key=value} (sorted by key; empty for none). */
    Map<String, Long> gauge(String name) {
        Map<String, Long> values = new TreeMap<>();
        for (MetricData data : reader.collectAllMetrics()) {
            if (data.getName().equals(name)) {
                for (LongPointData point : data.getLongGaugeData().getPoints()) {
                    values.put(describe(point.getAttributes()), point.getValue());
                }
            }
        }
        return values;
    }

    /** The points of a counter or an up-down counter of longs, by their attributes. */
    Map<String, Long> sum(String name) {
        Map<String, Long> values = new TreeMap<>();
        for (MetricData data : reader.collectAllMetrics()) {
            if (data.getName().equals(name)) {
                for (LongPointData point : data.getLongSumData().getPoints()) {
                    values.put(describe(point.getAttributes()), point.getValue());
                }
            }
        }
        return values;
    }

    private static String describe(Attributes attributes) {
        return attributes.asMap().entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().getKey()))
                .map(entry -> entry.getKey().getKey() + "=" + entry.getValue())
                .collect(Collectors.joining(","));
    }
}
