package dev.wallpaperhub.notification.digest;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code notification.catalog.*} in application.yml; {@code baseUrl} is {@code CATALOG_BASE_URL} (SERVICE-SPEC section 3), and README
 * section 8 gives the rest: 1 s, 2 retries, a circuit breaker; the digest is skipped when catalog does not answer.
 *
 * @param requestTimeout one call; with {@code connectTimeout} it keeps a catalog that hangs near the 1 s of README section 8
 * @param retries how often a call that failed with a network error or a 5xx is tried again
 * @param breakerThreshold failures in a row that open the circuit breaker
 * @param breakerOpenFor how long it stays open before one call is tried again
 */
@ConfigurationProperties("notification.catalog")
public record CatalogProperties(
        String baseUrl,
        @DefaultValue("500ms") Duration connectTimeout,
        @DefaultValue("1s") Duration requestTimeout,
        @DefaultValue("2") int retries,
        @DefaultValue("5") int breakerThreshold,
        @DefaultValue("10s") Duration breakerOpenFor) {}
