package dev.wallpaperhub.notification.digest;

import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import dev.wallpaperhub.platform.security.ClientCredentials;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * The REST client to catalog-service (README 8): bounded in time, retried twice for a network error or a 5xx, behind a circuit breaker,
 * with the token of the service itself. The contract of catalog has no "trending" operation, so the digest asks for the published
 * wallpapers by {@code favoriteCount,desc}. The answer is read as a map: a field that catalog adds must not break notification. No token
 * appears in a log line, an exception message or a problem response.
 */
public class HttpTrendingWallpapers implements TrendingWallpapers {

    private static final Logger LOG = LoggerFactory.getLogger(HttpTrendingWallpapers.class);

    private final HttpClient http;
    private final String baseUrl;
    private final CatalogProperties properties;
    private final ClientCredentials credentials;
    private final CircuitBreaker breaker;
    private final JsonMapper mapper;

    public HttpTrendingWallpapers(
            CatalogProperties properties, ClientCredentials credentials, JsonMapper mapper, CircuitBreaker breaker) {
        this.properties = properties;
        this.credentials = credentials;
        this.mapper = mapper;
        this.breaker = breaker;
        String url = properties.baseUrl() == null ? "" : properties.baseUrl();
        this.baseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.http = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public List<DigestItem> top(int count) {
        if (baseUrl.isEmpty()) {
            LOG.warn("CATALOG_BASE_URL is not set: there is no catalog to ask");
            throw AppException.dependencyDown("catalog");
        }
        String token = credentials.token();
        if (!breaker.allow()) {
            throw AppException.dependencyDown("catalog");
        }
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(baseUrl + "/api/v1/wallpapers?sort=favoriteCount,desc&size=" + count))
                .timeout(properties.requestTimeout())
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response = null;
        for (int attempt = 0; attempt <= properties.retries(); attempt++) {
            response = tryOnce(request);
            if (response != null && response.statusCode() < 500) {
                break;
            }
        }
        if (response == null) {
            breaker.failure();
            throw AppException.dependencyDown("catalog");
        }
        int status = response.statusCode();
        if (status == 200) {
            breaker.success();
            return parse(response.body(), count);
        }
        // 5xx and 429, but also 401 and 403: the token of this service was refused, which is not a reason to tell the users
        if (status == 401) {
            credentials.invalidate();
        }
        breaker.failure();
        LOG.warn("catalog-service answered {} for the digest", status);
        throw AppException.dependencyDown("catalog");
    }

    /** The answer, or {@code null} when the call did not get one. */
    private HttpResponse<String> tryOnce(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            String kind = e.getClass().getSimpleName();
            LOG.warn("catalog-service is not reachable: {}", kind);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            breaker.failure();
            throw AppException.dependencyDown("catalog");
        }
    }

    private List<DigestItem> parse(String body, int count) {
        try {
            Map<?, ?> json = mapper.readValue(body, Map.class);
            List<DigestItem> items = new ArrayList<>();
            if (json.get("items") instanceof List<?> list) {
                for (Object entry : list) {
                    DigestItem item = item(entry);
                    if (item != null && items.size() < count) {
                        items.add(item);
                    }
                }
            }
            return List.copyOf(items);
        } catch (RuntimeException e) {
            // 200 with a body that is not a page of wallpapers: catalog is broken
            breaker.failure();
            String kind = e.getClass().getSimpleName();
            LOG.warn("catalog-service answered with a page that cannot be read: {}", kind);
            throw AppException.dependencyDown("catalog");
        }
    }

    /** A wallpaper without a title is left out; an author without a name is the username, then nobody known ({@code ""}). */
    private static DigestItem item(Object entry) {
        if (!(entry instanceof Map<?, ?> wallpaper) || !(wallpaper.get("title") instanceof String title)) {
            return null;
        }
        if (title.isBlank()) {
            return null;
        }
        String author = "";
        if (wallpaper.get("author") instanceof Map<?, ?> who) {
            if (who.get("displayName") instanceof String name && !name.isBlank()) {
                author = name;
            } else if (who.get("username") instanceof String username) {
                author = username;
            }
        }
        return new DigestItem(title, author);
    }
}
