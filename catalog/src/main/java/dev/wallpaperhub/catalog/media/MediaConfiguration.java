package dev.wallpaperhub.catalog.media;

import dev.wallpaperhub.catalog.metrics.CatalogMetrics;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import dev.wallpaperhub.platform.security.ClientCredentials;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MediaProperties.class)
class MediaConfiguration {

    @Bean
    MediaClient mediaClient(
            MediaProperties properties, ClientCredentials credentials, JsonMapper mapper, CatalogMetrics metrics) {
        CircuitBreaker breaker =
                new CircuitBreaker(properties.breakerThreshold(), properties.breakerOpenFor(), System::nanoTime);
        metrics.watchBreaker("media", breaker::state);
        return new HttpMediaClient(properties, credentials, mapper, breaker);
    }
}
