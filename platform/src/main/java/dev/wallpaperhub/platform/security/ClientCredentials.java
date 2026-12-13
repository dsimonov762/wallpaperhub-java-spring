package dev.wallpaperhub.platform.security;

import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * The identity of the service itself for calls to other services (SERVICE-SPEC section 3: {@code OIDC_TOKEN_URI},
 * {@code OIDC_CLIENT_ID}, {@code OIDC_CLIENT_SECRET}): an access token of the client-credentials flow, kept until shortly before it
 * expires. Keycloak that cannot be reached is a clean {@code 503} through a circuit breaker, not a wait for the timeout of every
 * request. The secret and the token are never logged and appear in no exception message.
 */
public final class ClientCredentials {

    private static final Logger LOG = LoggerFactory.getLogger(ClientCredentials.class);
    private static final long DEFAULT_SECONDS = 60;
    /** A token is replaced this long before Keycloak says it expires, so that a call never starts with one that is about to. */
    private static final long SKEW_SECONDS = 30;

    /** The environment variables of the service, and the time that one call to Keycloak may take. */
    public record Settings(String tokenUri, String clientId, String clientSecret, Duration timeout) {}

    private final Settings settings;
    private final JsonMapper mapper;
    private final CircuitBreaker breaker;
    private final LongSupplier nanoTime;
    private final HttpClient http;
    private String token;
    private long fetchedAt;
    private long lifetimeNanos;

    public ClientCredentials(Settings settings, JsonMapper mapper, CircuitBreaker breaker, LongSupplier nanoTime) {
        this.settings = settings;
        this.mapper = mapper;
        this.breaker = breaker;
        this.nanoTime = nanoTime;
        this.http = HttpClient.newBuilder()
                .connectTimeout(settings.timeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /** The cached access token, or a new one. */
    public synchronized String token() {
        if (token != null && nanoTime.getAsLong() - fetchedAt < lifetimeNanos) {
            return token;
        }
        if (!breaker.allow()) {
            throw AppException.dependencyDown("keycloak");
        }
        HttpResponse<String> response = send();
        if (response.statusCode() != 200) {
            breaker.failure();
            LOG.warn("Keycloak refused the credentials of this service: {}", response.statusCode());
            throw AppException.dependencyDown("keycloak");
        }
        try {
            Map<?, ?> json = mapper.readValue(response.body(), Map.class);
            if (!(json.get("access_token") instanceof String access) || access.isBlank()) {
                throw new IllegalStateException("no access_token");
            }
            long seconds = json.get("expires_in") instanceof Number n ? n.longValue() : DEFAULT_SECONDS;
            token = access;
            fetchedAt = nanoTime.getAsLong();
            lifetimeNanos = Math.max(0, seconds - SKEW_SECONDS) * 1_000_000_000L;
            breaker.success();
            return access;
        } catch (RuntimeException e) {
            breaker.failure();
            LOG.warn("Keycloak sent no usable token: {}", e.getClass().getSimpleName());
            throw AppException.dependencyDown("keycloak");
        }
    }

    /** Forget the token, because the service that was called refused it: the next call fetches a new one. */
    public synchronized void invalidate() {
        token = null;
    }

    private HttpResponse<String> send() {
        String id = URLEncoder.encode(settings.clientId(), StandardCharsets.UTF_8);
        String secret = URLEncoder.encode(settings.clientSecret(), StandardCharsets.UTF_8);
        String form = "grant_type=client_credentials&client_id=" + id + "&client_secret=" + secret;
        HttpRequest request = HttpRequest.newBuilder(URI.create(settings.tokenUri()))
                .timeout(settings.timeout())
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
}
