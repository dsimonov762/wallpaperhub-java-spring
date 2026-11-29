package dev.wallpaperhub.account.media;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code account.media.*} in application.yml; {@code baseUrl} is {@code MEDIA_BASE_URL} (SERVICE-SPEC section 3).
 *
 * @param requestTimeout the whole call; with {@code connectTimeout} it keeps a media-service that hangs under the 3 s of the chaos scenario
 * @param breakerThreshold failures in a row that open the circuit breaker
 * @param breakerOpenFor how long it stays open before one call is tried again
 */
@ConfigurationProperties("account.media")
public record MediaProperties(
        String baseUrl,
        @DefaultValue("1s") Duration connectTimeout,
        @DefaultValue("2s") Duration requestTimeout,
        @DefaultValue("5") int breakerThreshold,
        @DefaultValue("10s") Duration breakerOpenFor) {}
