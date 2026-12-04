package dev.wallpaperhub.account.keycloak;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(KeycloakProperties.class)
class KeycloakConfiguration {

    @Bean
    KeycloakAdmin keycloakAdmin(KeycloakProperties properties, JsonMapper mapper) {
        return new HttpKeycloakAdmin(properties, mapper);
    }
}
