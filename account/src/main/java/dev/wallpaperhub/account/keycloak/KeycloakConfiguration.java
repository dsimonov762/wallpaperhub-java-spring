package dev.wallpaperhub.account.keycloak;

import dev.wallpaperhub.account.metrics.AccountMetrics;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(KeycloakProperties.class)
class KeycloakConfiguration {

    /** One breaker for the admin API and the token endpoints: it is one Keycloak. */
    @Bean
    CircuitBreaker keycloakBreaker(KeycloakProperties properties, AccountMetrics metrics) {
        CircuitBreaker breaker =
                new CircuitBreaker(properties.breakerThreshold(), properties.breakerOpenFor(), System::nanoTime);
        metrics.watchBreaker("keycloak", breaker::state);
        return breaker;
    }

    @Bean
    KeycloakAdmin keycloakAdmin(KeycloakProperties properties, JsonMapper mapper, CircuitBreaker keycloakBreaker) {
        return new HttpKeycloakAdmin(properties, mapper, keycloakBreaker, System::nanoTime);
    }

    @Bean
    KeycloakTokens keycloakTokens(KeycloakProperties properties, JsonMapper mapper, CircuitBreaker keycloakBreaker) {
        return new HttpKeycloakTokens(properties, mapper, keycloakBreaker);
    }
}
