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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The Keycloak admin API over {@code java.net.http.HttpClient}: bounded in time and behind a circuit breaker, like the client to
 * media-service. The calls carry the access token of account-service's own client (client credentials, cached until shortly before
 * it expires; one retry with a fresh token when Keycloak answers 401).
 *
 * <p>The client secret, the access token and the password of a new user are never logged, and no exception message or problem
 * response contains them.
 */
public class HttpKeycloakAdmin implements KeycloakAdmin {

    private static final Logger LOG = LoggerFactory.getLogger(HttpKeycloakAdmin.class);

    /** A token is replaced this long before it expires. */
    private static final long TOKEN_SKEW_SECONDS = 30;

    private static final long DEFAULT_TOKEN_SECONDS = 60;

    private final HttpClient http;
    private final KeycloakProperties properties;
    private final CircuitBreaker breaker;
    private final JsonMapper mapper;
    private final LongSupplier nanoTime;
    private final String usersUrl;
    private String token;
    private long tokenFetchedAt;
    private long tokenLifetimeNanos;

    HttpKeycloakAdmin(KeycloakProperties properties, JsonMapper mapper, CircuitBreaker breaker, LongSupplier nanos) {
        this.properties = properties;
        this.mapper = mapper;
        this.breaker = breaker;
        this.nanoTime = nanos;
        String base = properties.baseUrl().endsWith("/")
                ? properties.baseUrl().substring(0, properties.baseUrl().length() - 1)
                : properties.baseUrl();
        this.usersUrl = base + "/admin/realms/" + encode(properties.realm()) + "/users";
        this.http = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public UUID createUser(NewKeycloakUser user) {
        HttpResponse<String> response = call("POST", usersUrl, userJson(user));
        int status = response.statusCode();
        return switch (status) {
            case 201 -> created(response);
            case 409, 400 -> {
                breaker.success();
                throw refused(status, message(response.body()));
            }
            default -> {
                breaker.failure();
                LOG.warn("Keycloak answered {} to a user creation", status);
                throw AppException.dependencyDown("keycloak");
            }
        };
    }

    @Override
    public void disableUser(UUID id) {
        String url = usersUrl + "/" + id;
        if (!breaker.allow()) {
            throw AppException.dependencyDown("keycloak");
        }
        HttpResponse<String> found = send("GET", url, null);
        if (found.statusCode() == 404) {
            breaker.success();
            return;
        }
        if (found.statusCode() != 200) {
            throw failed(found.statusCode(), "a user lookup");
        }
        // the whole representation goes back: a partial update can fail the user profile of Keycloak or drop attributes
        HttpResponse<String> updated = send("PUT", url, disabled(found.body()));
        if (updated.statusCode() != 204) {
            throw failed(updated.statusCode(), "a user update");
        }
        breaker.success();
    }

    @Override
    public void deleteUser(UUID id) {
        HttpResponse<String> response = call("DELETE", usersUrl + "/" + id, null);
        int status = response.statusCode();
        if (status == 204 || status == 404) {
            breaker.success();
            return;
        }
        throw failed(status, "a user deletion");
    }

    private AppException failed(int status, String what) {
        breaker.failure();
        LOG.warn("Keycloak answered {} to {}", status, what);
        return AppException.dependencyDown("keycloak");
    }

    private String disabled(String representation) {
        try {
            ObjectNode user = (ObjectNode) mapper.readTree(representation);
            user.put("enabled", false);
            return mapper.writeValueAsString(user);
        } catch (RuntimeException e) {
            breaker.failure();
            LOG.warn("Keycloak sent no usable user: {}", e.getClass().getSimpleName());
            throw AppException.dependencyDown("keycloak");
        }
    }

    /** Keycloak answered, so it works: the user is refused ({@code 409}: name or address taken; {@code 400}: not valid). */
    private static KeycloakRefusedException refused(int status, String message) {
        if (status == 409) {
            if (message.contains("email")) {
                return new KeycloakRefusedException(KeycloakRefusedException.Reason.EMAIL_TAKEN);
            }
            return new KeycloakRefusedException(KeycloakRefusedException.Reason.USERNAME_TAKEN);
        }
        if (message.contains("password")) {
            return new KeycloakRefusedException(KeycloakRefusedException.Reason.PASSWORD);
        }
        return new KeycloakRefusedException(KeycloakRefusedException.Reason.INVALID);
    }

    /** The id is the last segment of the {@code Location} header of the {@code 201}. */
    private UUID created(HttpResponse<String> response) {
        String location = response.headers().firstValue("Location").orElse("");
        try {
            UUID id = UUID.fromString(location.substring(location.lastIndexOf('/') + 1));
            breaker.success();
            return id;
        } catch (IllegalArgumentException e) {
            // the user exists in Keycloak but its id is unknown: nothing here can undo it
            breaker.failure();
            LOG.error("Keycloak created a user but its Location header has no user id");
            throw AppException.dependencyDown("keycloak");
        }
    }

    /**
     * One admin call with the token of this service. A {@code 401} means the token is no longer accepted (revoked, or Keycloak was
     * restarted): it is dropped and the call is made once more. The caller must report the outcome to the breaker.
     */
    private HttpResponse<String> call(String method, String url, String json) {
        if (!breaker.allow()) {
            throw AppException.dependencyDown("keycloak");
        }
        return send(method, url, json);
    }

    /** As {@link #call}, for a caller that has asked the breaker already and makes several requests. */
    private HttpResponse<String> send(String method, String url, String json) {
        try {
            HttpResponse<String> response = exchange(method, url, json, token());
            if (response.statusCode() == 401) {
                dropToken();
                response = exchange(method, url, json, token());
            }
            return response;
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

    private HttpResponse<String> exchange(String method, String url, String json, String bearer)
            throws IOException, InterruptedException {
        HttpRequest.BodyPublisher body = HttpRequest.BodyPublishers.noBody();
        if (json != null) {
            body = HttpRequest.BodyPublishers.ofString(json);
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                .timeout(properties.requestTimeout())
                .header("Authorization", "Bearer " + bearer)
                .header("Accept", "application/json")
                .method(method, body);
        if (json != null) {
            request.header("Content-Type", "application/json");
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private synchronized void dropToken() {
        token = null;
    }

    /** The cached access token, or a new one. Reports its own failures to the breaker. */
    private synchronized String token() {
        if (token != null && nanoTime.getAsLong() - tokenFetchedAt < tokenLifetimeNanos) {
            return token;
        }
        String id = encode(properties.clientId());
        String secret = encode(properties.clientSecret());
        String form = "grant_type=client_credentials&client_id=" + id + "&client_secret=" + secret;
        HttpRequest request = HttpRequest.newBuilder(URI.create(properties.tokenUri()))
                .timeout(properties.requestTimeout())
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            breaker.failure();
            LOG.warn("Keycloak is not reachable: {}", e.getClass().getSimpleName());
            throw AppException.dependencyDown("keycloak");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            breaker.failure();
            throw AppException.dependencyDown("keycloak");
        }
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
            long seconds = json.get("expires_in") instanceof Number n ? n.longValue() : DEFAULT_TOKEN_SECONDS;
            token = access;
            tokenFetchedAt = nanoTime.getAsLong();
            tokenLifetimeNanos = Math.max(0, seconds - TOKEN_SKEW_SECONDS) * 1_000_000_000L;
            return access;
        } catch (RuntimeException e) {
            breaker.failure();
            LOG.warn("Keycloak sent no usable token: {}", e.getClass().getSimpleName());
            throw AppException.dependencyDown("keycloak");
        }
    }

    private String userJson(NewKeycloakUser user) {
        Map<String, Object> credential = new LinkedHashMap<>();
        credential.put("type", "password");
        credential.put("value", user.password());
        credential.put("temporary", false);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", user.username());
        body.put("email", user.email());
        body.put("enabled", true);
        body.put("emailVerified", false);
        // Keycloak's default user profile wants a first and a last name before a user can sign in with a password; the
        // real
        // profile is the one of this service, so the display name and the username stand in
        body.put("firstName", user.displayName());
        body.put("lastName", user.username());
        body.put("attributes", Map.of("locale", List.of(user.locale())));
        body.put("credentials", List.of(credential));
        return mapper.writeValueAsString(body);
    }

    /** {@code errorMessage} of a Keycloak error body, lower case; empty when there is none. */
    private String message(String body) {
        try {
            Object message = mapper.readValue(body, Map.class).get("errorMessage");
            return message instanceof String text ? text.toLowerCase(Locale.ROOT) : "";
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
