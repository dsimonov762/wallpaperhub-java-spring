package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.search.WallpaperIndex;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The indexer of the search index. {@code catalog.search.indexing.enabled=false} replaces it with {@link NoWallpaperIndexer};
 * {@code catalog.search.indexing.retry-delay} is how often a change that could not be written is tried again.
 * The reconcile job runs only with a real indexer; {@code catalog.search.reconcile.enabled=false} turns it off, and
 * {@code catalog.search.reconcile.initial-delay} and {@code .interval} say when it runs.
 */
@Configuration(proxyBeanMethods = false)
class IndexerConfiguration {

    @Bean
    @ConditionalOnProperty(
            prefix = "catalog.search.indexing",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    WallpaperIndexer wallpaperIndexer(
            WallpaperStore store,
            WallpaperIndex index,
            @Value("${catalog.search.indexing.retry-delay:10s}") Duration retryDelay) {
        return ElasticsearchIndexer.running(store, index, retryDelay);
    }

    @Bean
    @ConditionalOnProperty(prefix = "catalog.search.indexing", name = "enabled", havingValue = "false")
    WallpaperIndexer noWallpaperIndexer() {
        return new NoWallpaperIndexer();
    }

    @Bean
    @ConditionalOnProperty(
            prefix = "catalog.search",
            name = {"indexing.enabled", "reconcile.enabled"},
            havingValue = "true",
            matchIfMissing = true)
    ReconcileJob reconcileJob(
            WallpaperStore store,
            WallpaperIndex index,
            WallpaperIndexer indexer,
            @Value("${catalog.search.reconcile.initial-delay:1m}") Duration initialDelay,
            @Value("${catalog.search.reconcile.interval:10m}") Duration interval) {
        return new ReconcileJob(new IndexReconciler(store, index, indexer), initialDelay, interval);
    }
}
