package dev.wallpaperhub.account.keycloak;

import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * The token and logout endpoints of Keycloak over {@code java.net.http.HttpClient}, with the timeouts and the circuit breaker of
 * {@link HttpKeycloakAdmin} (the breaker is the same object: it is one Keycloak). Refresh tokens and new tokens are never logged.
 */
public class HttpKeycloakTokens implements KeycloakTokens {

    private static final Logger LOG = LoggerFactory.getLogger(HttpKeycloakTokens.class);

    private final HttpClient http;
    private final KeycloakProperties properties;
    private final CircuitBreaker breaker;
    private final JsonMapper mapper;
    private final String logoutUrl;

    HttpKeycloakTokens(KeycloakProperties properties, JsonMapper mapper, CircuitBreaker breaker) {
        this.properties = properties;
        this.mapper = mapper;
        this.breaker = breaker;
        String base = properties.baseUrl().endsWith("/")
                ? properties.baseUrl().substring(0, properties.baseUrl().length() - 1)
                : properties.baseUrl();
        this.logoutUrl = base + "/realms/" + encode(properties.realm()) + "/protocol/openid-connect/logout";
        this.http = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public TokenSet refresh(String clientId, String refreshToken) {
        String client = encode(clientId);
        String token = encode(refreshToken);
        String form = "grant_type=refresh_token&client_id=" + client + "&refresh_token=" + token;
        HttpResponse<String> response = post(properties.tokenUri(), form);
        if (response.statusCode() != 200) {
            throw failed(response.statusCode(), "a token refresh");
        }
        return tokenSet(response.body());
    }

    @Override
    public void logout(String clientId, String refreshToken) {
        String form = "client_id=" + encode(clientId) + "&refresh_token=" + encode(refreshToken);
        HttpResponse<String> response = post(logoutUrl, form);
        int status = response.statusCode();
        if (status == 204 || status == 200) {
            breaker.success();
            return;
        }
        throw failed(status, "a logout");
    }

    /** Keycloak answered {@code 400} or {@code 401}: it works, and refuses the token. Anything else is Keycloak failing. */
    private RuntimeException failed(int status, String what) {
        if (status == 400 || status == 401) {
            breaker.success();
            return new RefreshTokenRefusedException();
        }
        breaker.failure();
        LOG.warn("Keycloak answered {} to {}", status, what);
        return AppException.dependencyDown("keycloak");
    }

    private TokenSet tokenSet(String body) {
        try {
            Map<?, ?> json = mapper.readValue(body, Map.class);
            Object access = json.get("access_token");
            Object refresh = json.get("refresh_token");
            if (!(access instanceof String accessToken) || !(refresh instanceof String refreshToken)) {
                throw new IllegalStateException("no tokens");
            }
            long expires = json.get("expires_in") instanceof Number n ? n.longValue() : 0;
            long refreshExpires = json.get("refresh_expires_in") instanceof Number n ? n.longValue() : 0;
            breaker.success();
            return new TokenSet(accessToken, refreshToken, "Bearer", expires, refreshExpires);
        } catch (RuntimeException e) {
            breaker.failure();
            LOG.warn("Keycloak sent no usable tokens: {}", e.getClass().getSimpleName());
            throw AppException.dependencyDown("keycloak");
        }
    }

    private HttpResponse<String> post(String url, String form) {
        if (!breaker.allow()) {
            throw AppException.dependencyDown("keycloak");
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(properties.requestTimeout())
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            breaker.failure();
            LOG.warn("Keycloak is not reachable: {}", e.getClass().getSimpleName());
            throw AppException.dependencyDown("keycloak");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            breaker.failure();
            throw AppException.dependencyDown("keycloak");
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
