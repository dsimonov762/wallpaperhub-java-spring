package dev.wallpaperhub.catalog.media;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code catalog.media.*} in application.yml; {@code baseUrl} is {@code MEDIA_BASE_URL} (SERVICE-SPEC section 3).
 *
 * @param requestTimeout the whole call; with {@code connectTimeout} it keeps a media-service that hangs under the 1 s of README section 8
 * @param bulkhead calls to media at the same time; more are refused at once with 503, so that a slow media cannot take every thread of catalog
 * @param breakerThreshold failures in a row that open the circuit breaker
 * @param breakerOpenFor how long it stays open before one call is tried again
 */
@ConfigurationProperties("catalog.media")
public record MediaProperties(
        String baseUrl,
        @DefaultValue("500ms") Duration connectTimeout,
        @DefaultValue("1s") Duration requestTimeout,
        @DefaultValue("20") int bulkhead,
        @DefaultValue("5") int breakerThreshold,
        @DefaultValue("10s") Duration breakerOpenFor) {}
