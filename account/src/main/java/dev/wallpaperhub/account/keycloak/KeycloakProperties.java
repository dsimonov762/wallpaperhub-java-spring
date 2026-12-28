package dev.wallpaperhub.account.keycloak;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code account.keycloak.*} in application.yml: {@code baseUrl} is {@code KEYCLOAK_BASE_URL}, {@code realm} is
 * {@code KEYCLOAK_REALM}, {@code tokenUri}, {@code clientId} and {@code clientSecret} are {@code OIDC_TOKEN_URI},
 * {@code OIDC_CLIENT_ID} and {@code OIDC_CLIENT_SECRET} (SERVICE-SPEC section 3): the identity of account-service for the admin API.
 *
 * @param connectTimeout the connect of the admin calls; the token request uses {@code requestTimeout} for its connect
 * @param requestTimeout one request to Keycloak, so that a Keycloak that hangs answers 503 after a few seconds
 * @param breakerThreshold failures in a row that open the circuit breaker
 * @param breakerOpenFor how long it stays open before one call is tried again
 */
@ConfigurationProperties("account.keycloak")
public record KeycloakProperties(
        String baseUrl,
        String realm,
        String tokenUri,
        String clientId,
        String clientSecret,
        @DefaultValue("1s") Duration connectTimeout,
        @DefaultValue("3s") Duration requestTimeout,
        @DefaultValue("5") int breakerThreshold,
        @DefaultValue("10s") Duration breakerOpenFor) {

    /** Without the secret: a properties object that ends up in a log line or an exception message must not leak it. */
    @Override
    public String toString() {
        return "KeycloakProperties[baseUrl=" + baseUrl + ", realm=" + realm + ", clientId=" + clientId + "]";
    }
}
