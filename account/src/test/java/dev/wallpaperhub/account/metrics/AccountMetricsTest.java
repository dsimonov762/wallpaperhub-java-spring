package dev.wallpaperhub.account.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class AccountMetricsTest {

    private final RecordedMetrics recorded = new RecordedMetrics();
    private final AccountMetrics metrics = recorded.metrics();

    @Test
    void theHitRatioIsNotExportedBeforeTheFirstRead() {
        assertThat(recorded.doubleValues("cache.hit.ratio")).isEmpty();
    }

    @Test
    void theHitRatioIsTheShareOfReadsThatFoundAnEntry() {
        metrics.cacheRead("user", false);
        metrics.cacheRead("user", true);
        metrics.cacheRead("user", true);
        metrics.cacheRead("user", true);

        assertThat(recorded.doubleValues("cache.hit.ratio")).containsOnlyKeys("cache=user");
        assertThat(recorded.doubleValues("cache.hit.ratio").get("cache=user")).isEqualTo(0.75);
    }

    @Test
    void everyCacheHasItsOwnRatio() {
        metrics.cacheRead("user", true);
        metrics.cacheRead("other", false);

        assertThat(recorded.doubleValues("cache.hit.ratio"))
                .containsEntry("cache=user", 1.0)
                .containsEntry("cache=other", 0.0);
    }

    @Test
    void theRatioFollowsTheRecentReadsAndNotTheWholeLifeOfTheService() {
        for (long i = 0; i < AccountMetrics.WINDOW; i++) {
            metrics.cacheRead("user", true);
        }
        assertThat(recorded.doubleValues("cache.hit.ratio").get("cache=user")).isEqualTo(1.0);

        // after a long run of misses the old hits no longer hold the ratio up
        for (long i = 0; i < 3 * AccountMetrics.WINDOW; i++) {
            metrics.cacheRead("user", false);
        }
        assertThat(recorded.doubleValues("cache.hit.ratio").get("cache=user")).isLessThan(0.1);
    }

    @Test
    void aBreakerIsReadWhenTheMetricsAreCollected() {
        AtomicInteger keycloak = new AtomicInteger(0);
        metrics.watchBreaker("keycloak", keycloak::get);
        metrics.watchBreaker("media", () -> 2);

        assertThat(recorded.longValues("circuit.breaker.state"))
                .containsEntry("name=keycloak", 0L)
                .containsEntry("name=media", 2L);

        keycloak.set(1);
        assertThat(recorded.longValues("circuit.breaker.state")).containsEntry("name=keycloak", 1L);
    }

    @Test
    void theLagOfTheConsumerIsReportedPerGroupAndTopic() {
        metrics.consumerLag("account", "media.asset.processed.v1", 7);
        metrics.consumerLag("account", "media.asset.rejected.v1", 0);

        assertThat(recorded.longValues("kafka.consumer.lag"))
                .containsEntry("group=account,topic=media.asset.processed.v1", 7L)
                .containsEntry("group=account,topic=media.asset.rejected.v1", 0L);
    }
}
