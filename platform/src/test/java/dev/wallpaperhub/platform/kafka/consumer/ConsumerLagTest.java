package dev.wallpaperhub.platform.kafka.consumer;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ConsumerLagTest {

    private static final AttributeKey<String> GROUP = AttributeKey.stringKey("group");
    private static final AttributeKey<String> TOPIC = AttributeKey.stringKey("topic");

    private final InMemoryMetricReader reader = InMemoryMetricReader.create();
    private ConsumerLag lag;

    @BeforeEach
    void setUp() {
        SdkMeterProvider provider =
                SdkMeterProvider.builder().registerMetricReader(reader).build();
        lag = new ConsumerLag(provider.get("test"));
    }

    private Map<String, Long> exported() {
        Map<String, Long> values = new TreeMap<>();
        for (MetricData data : reader.collectAllMetrics()) {
            if (data.getName().equals("kafka.consumer.lag")) {
                for (LongPointData point : data.getLongGaugeData().getPoints()) {
                    String group = point.getAttributes().get(GROUP);
                    String topic = point.getAttributes().get(TOPIC);
                    values.put(group + "/" + topic, point.getValue());
                }
            }
        }
        return values;
    }

    @Test
    void nothingIsExportedBeforeTheConsumerReports() {
        assertThat(exported()).isEmpty();
    }

    @Test
    void theLatestLagOfEveryGroupAndTopicIsExportedAndNeverNegative() {
        lag.lag("account", "media.asset.processed.v1", 5);
        lag.lag("account", "media.asset.rejected.v1", 0);
        lag.lag("account", "media.asset.processed.v1", 2); // the latest value wins
        lag.lag("account", "media.asset.processed.v1.retry.1", -3);

        assertThat(exported())
                .containsOnly(
                        Map.entry("account/media.asset.processed.v1", 2L),
                        Map.entry("account/media.asset.rejected.v1", 0L),
                        Map.entry("account/media.asset.processed.v1.retry.1", 0L));
    }
}
