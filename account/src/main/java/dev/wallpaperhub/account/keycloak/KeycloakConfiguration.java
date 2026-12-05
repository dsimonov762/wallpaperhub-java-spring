package dev.wallpaperhub.account.keycloak;

import dev.wallpaperhub.account.resilience.CircuitBreaker;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(KeycloakProperties.class)
class KeycloakConfiguration {

    /** One breaker for the admin API and the token endpoints: it is one Keycloak. */
    @Bean
    CircuitBreaker keycloakBreaker(KeycloakProperties properties) {
        return new CircuitBreaker(properties.breakerThreshold(), properties.breakerOpenFor(), System::nanoTime);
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
