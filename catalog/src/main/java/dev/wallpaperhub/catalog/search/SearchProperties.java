package dev.wallpaperhub.catalog.search;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code catalog.search.*} in application.yml; {@code url} is {@code ELASTICSEARCH_URL}. README section 8: catalog to Elasticsearch has
 * 2 s, one retry and its own pool, and a search that cannot be answered falls back to a degraded MongoDB query.
 *
 * @param index the alias that the search reads (the index behind it is {@code wallpapers-v1}, created by {@code make schemas})
 * @param requestTimeout one try; with {@code connectTimeout} and the retry the answer is still within a few seconds
 * @param retries tries after the first one, for a call that did not reach Elasticsearch or got a 5xx or 429
 * @param bulkhead calls at the same time; more are refused at once (the fallback answers), so that a slow Elasticsearch cannot take every thread
 * @param breakerThreshold failures in a row (of whole calls, retries included) that open the circuit breaker
 * @param breakerOpenFor how long it stays open before one call is tried again
 */
@ConfigurationProperties("catalog.search")
public record SearchProperties(
        String url,
        @DefaultValue("wallpapers") String index,
        @DefaultValue("500ms") Duration connectTimeout,
        @DefaultValue("2s") Duration requestTimeout,
        @DefaultValue("1") int retries,
        @DefaultValue("20") int bulkhead,
        @DefaultValue("5") int breakerThreshold,
        @DefaultValue("10s") Duration breakerOpenFor) {}
