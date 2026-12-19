package dev.wallpaperhub.catalog.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CatalogMetricsTest {

    private final RecordedMetrics recorded = new RecordedMetrics();
    private final CatalogMetrics metrics = recorded.metrics();

    @Test
    void nothingIsExportedBeforeABreakerIsWatched() {
        assertThat(recorded.longValues("circuit.breaker.state")).isEmpty();
    }

    @Test
    void aBreakerIsReadWhenTheMetricsAreCollected() {
        AtomicInteger elasticsearch = new AtomicInteger(0);
        metrics.watchBreaker("elasticsearch", elasticsearch::get);
        metrics.watchBreaker("account", () -> 2);

        assertThat(recorded.longValues("circuit.breaker.state"))
                .containsEntry("name=elasticsearch", 0L)
                .containsEntry("name=account", 2L);

        elasticsearch.set(1);
        assertThat(recorded.longValues("circuit.breaker.state")).containsEntry("name=elasticsearch", 1L);
    }

    @Test
    void theLagOfTheConsumerIsReportedPerGroupAndTopic() {
        metrics.consumerLag("catalog", "media.asset.processed.v1", 7);
        metrics.consumerLag("catalog", "account.user.deleted.v1", 0);

        assertThat(recorded.longValues("kafka.consumer.lag"))
                .containsEntry("group=catalog,topic=media.asset.processed.v1", 7L)
                .containsEntry("group=catalog,topic=account.user.deleted.v1", 0L);
    }
}
