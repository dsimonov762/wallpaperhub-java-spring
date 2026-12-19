package dev.wallpaperhub.catalog.search;

import dev.wallpaperhub.catalog.metrics.CatalogMetrics;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SearchProperties.class)
class SearchConfiguration {

    @Bean
    WallpaperSearch wallpaperSearch(SearchProperties properties, JsonMapper mapper, CatalogMetrics metrics) {
        CircuitBreaker breaker =
                new CircuitBreaker(properties.breakerThreshold(), properties.breakerOpenFor(), System::nanoTime);
        metrics.watchBreaker("elasticsearch", breaker::state);
        return new ElasticsearchSearch(properties, mapper, breaker);
    }

    /** The writes have a breaker of their own: a document that fails must not send the searches to the fallback. */
    @Bean
    WallpaperIndex wallpaperIndex(SearchProperties properties, JsonMapper mapper, CatalogMetrics metrics) {
        CircuitBreaker breaker =
                new CircuitBreaker(properties.breakerThreshold(), properties.breakerOpenFor(), System::nanoTime);
        metrics.watchBreaker("elasticsearch-index", breaker::state);
        return new ElasticsearchIndex(properties, mapper, breaker);
    }
}
