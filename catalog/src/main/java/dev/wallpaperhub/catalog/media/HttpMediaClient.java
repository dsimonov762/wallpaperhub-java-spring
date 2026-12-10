package dev.wallpaperhub.catalog.media;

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
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * The REST client to media-service (README 4.1 and 8): bounded in time, at most {@code bulkhead} calls at once, behind a circuit
 * breaker, with the token of the service itself. The OpenTelemetry agent instruments {@code java.net.http.HttpClient}, so the call
 * is a span of the request's trace. The answer is read as a map, not as a record: a field that media adds must not break catalog.
 * No token appears in a log line, an exception message or a problem response.
 */
public class HttpMediaClient implements MediaClient {

    private static final Logger LOG = LoggerFactory.getLogger(HttpMediaClient.class);

    private final HttpClient http;
    private final String baseUrl;
    private final MediaProperties properties;
    private final ClientCredentials credentials;
    private final CircuitBreaker breaker;
    private final Semaphore bulkhead;
    private final JsonMapper mapper;

    public HttpMediaClient(
            MediaProperties properties, ClientCredentials credentials, JsonMapper mapper, CircuitBreaker breaker) {
        this.properties = properties;
        this.credentials = credentials;
        this.mapper = mapper;
        this.breaker = breaker;
        this.bulkhead = new Semaphore(properties.bulkhead());
        String url = properties.baseUrl();
        this.baseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.http = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public MediaAsset asset(String assetId) {
        if (!bulkhead.tryAcquire()) {
            LOG.warn("too many calls to media-service at once");
            throw AppException.dependencyDown("media");
        }
        try {
            return call(assetId);
        } finally {
            bulkhead.release();
        }
    }

    private MediaAsset call(String assetId) {
        String token = credentials.token();
        if (!breaker.allow()) {
            throw AppException.dependencyDown("media");
        }
        HttpResponse<String> response;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/media/" + assetId))
                    .timeout(properties.requestTimeout())
                    .header("Authorization", "Bearer " + token)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            breaker.failure();
            LOG.warn("media-service is not reachable: {}", e.getClass().getSimpleName());
            throw AppException.dependencyDown("media");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            breaker.failure();
            throw AppException.dependencyDown("media");
        }
        int status = response.statusCode();
        if (status == 200) {
            breaker.success();
            return parse(response.body());
        }
        if (status == 404) {
            breaker.success();
            throw AppException.notFound("media.asset-not-found");
        }
        // 5xx and 429, but also 401 and 403: the token of this service was refused, which is not the caller's problem
        if (status == 401) {
            credentials.invalidate();
        }
        breaker.failure();
        LOG.warn("media-service answered {} for an asset lookup", status);
        throw AppException.dependencyDown("media");
    }

    private MediaAsset parse(String body) {
        try {
            Map<?, ?> json = mapper.readValue(body, Map.class);
            List<MediaAsset.Variant> variants = new ArrayList<>();
            if (json.get("variants") instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> v && v.get("url") instanceof String url) {
                        String kind = String.valueOf(v.get("kind"));
                        int width = intOf(v.get("width"));
                        int height = intOf(v.get("height"));
                        variants.add(new MediaAsset.Variant(kind, url, width, height));
                    }
                }
            }
            List<String> palette = new ArrayList<>();
            if (json.get("palette") instanceof List<?> colors) {
                for (Object color : colors) {
                    palette.add(String.valueOf(color));
                }
            }
            return new MediaAsset(
                    String.valueOf(json.get("id")),
                    String.valueOf(json.get("ownerId")),
                    String.valueOf(json.get("purpose")),
                    String.valueOf(json.get("status")),
                    json.get("width") instanceof Number w ? Integer.valueOf(w.intValue()) : null,
                    json.get("height") instanceof Number h ? Integer.valueOf(h.intValue()) : null,
                    json.get("blurhash") instanceof String hash ? hash : null,
                    List.copyOf(palette),
                    List.copyOf(variants));
        } catch (RuntimeException e) {
            // 200 with a body that is not a MediaAsset: media is broken, not the caller
            breaker.failure();
            String type = e.getClass().getSimpleName();
            LOG.warn("media-service answered with an asset that cannot be read: {}", type);
            throw AppException.dependencyDown("media");
        }
    }

    private static int intOf(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }
}
