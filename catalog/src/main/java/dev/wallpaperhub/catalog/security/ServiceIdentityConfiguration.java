package dev.wallpaperhub.catalog.security;

import dev.wallpaperhub.catalog.metrics.CatalogMetrics;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import dev.wallpaperhub.platform.security.ClientCredentials;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OidcProperties.class)
class ServiceIdentityConfiguration {

    @Bean
    ClientCredentials clientCredentials(OidcProperties properties, JsonMapper mapper, CatalogMetrics metrics) {
        ClientCredentials.Settings settings = new ClientCredentials.Settings(
                properties.tokenUri(), properties.clientId(), properties.clientSecret(), properties.timeout());
        CircuitBreaker breaker =
                new CircuitBreaker(properties.breakerThreshold(), properties.breakerOpenFor(), System::nanoTime);
        metrics.watchBreaker("keycloak", breaker::state);
        return new ClientCredentials(settings, mapper, breaker, System::nanoTime);
    }
}
