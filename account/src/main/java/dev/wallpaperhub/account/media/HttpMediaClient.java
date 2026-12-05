package dev.wallpaperhub.account.media;

import dev.wallpaperhub.account.resilience.CircuitBreaker;
import dev.wallpaperhub.platform.problem.AppException;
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
 * The REST client to media-service (README 4.2): bounded in time, behind a circuit breaker, and with the answers of media turned
 * into the problem codes of account.yaml. The OpenTelemetry agent instruments {@code java.net.http.HttpClient}, so the call is a
 * span of the request's trace and carries its {@code traceparent}.
 *
 * <p>The {@code Authorization} header is the caller's and is only passed on: it is never logged, and no exception message or
 * problem response contains it.
 */
public class HttpMediaClient implements MediaClient {

    private static final Logger LOG = LoggerFactory.getLogger(HttpMediaClient.class);

    private final HttpClient http;
    private final String baseUrl;
    private final MediaProperties properties;
    private final CircuitBreaker breaker;
    private final JsonMapper mapper;

    public HttpMediaClient(MediaProperties properties, JsonMapper mapper) {
        this(
                properties,
                mapper,
                new CircuitBreaker(properties.breakerThreshold(), properties.breakerOpenFor(), System::nanoTime));
    }

    HttpMediaClient(MediaProperties properties, JsonMapper mapper, CircuitBreaker breaker) {
        this.properties = properties;
        this.mapper = mapper;
        this.breaker = breaker;
        this.baseUrl = properties.baseUrl().endsWith("/")
                ? properties.baseUrl().substring(0, properties.baseUrl().length() - 1)
                : properties.baseUrl();
        this.http = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public MediaAsset asset(String assetId, String authorization) {
        if (!breaker.allow()) {
            throw AppException.dependencyDown("media");
        }
        HttpResponse<String> response;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/media/" + assetId))
                    .timeout(properties.requestTimeout())
                    .header("Authorization", authorization)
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
        return switch (status) {
            case 200 -> {
                breaker.success();
                yield parse(response.body());
            }
            case 404 -> {
                breaker.success();
                throw AppException.notFound("media.asset-not-found");
            }
            case 403 -> {
                breaker.success();
                throw AppException.forbidden("media.asset-not-owned");
            }
            default -> {
                // 5xx, but also 401 (the token that the caller just used was refused: not the caller's problem to
                // solve) and 429
                breaker.failure();
                LOG.warn("media-service answered {} for an asset lookup", status);
                throw AppException.dependencyDown("media");
            }
        };
    }

    private MediaAsset parse(String body) {
        try {
            Map<?, ?> json = mapper.readValue(body, Map.class);
            List<MediaAsset.Variant> variants = new ArrayList<>();
            if (json.get("variants") instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> v && v.get("url") instanceof String url) {
                        variants.add(new MediaAsset.Variant(
                                String.valueOf(v.get("kind")), url, intOf(v.get("width")), intOf(v.get("height"))));
                    }
                }
            }
            return new MediaAsset(
                    String.valueOf(json.get("id")),
                    String.valueOf(json.get("ownerId")),
                    String.valueOf(json.get("purpose")),
                    String.valueOf(json.get("status")),
                    List.copyOf(variants));
        } catch (RuntimeException e) {
            // 200 with a body that is not a MediaAsset: media is broken, not the caller
            breaker.failure();
            LOG.warn(
                    "media-service answered with an asset that cannot be read: {}",
                    e.getClass().getSimpleName());
            throw AppException.dependencyDown("media");
        }
    }

    private static int intOf(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }
}
