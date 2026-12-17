package dev.wallpaperhub.catalog.search;

import dev.wallpaperhub.platform.resilience.CircuitBreaker;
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
 * The search over Elasticsearch's REST API with {@code java.net.http.HttpClient} (the OpenTelemetry agent instruments it, so a search is
 * a span of the request's trace): bounded in time, one retry for a call that did not get through, at most {@code bulkhead} calls at once,
 * behind a circuit breaker. Anything that is not a usable result is a {@link SearchUnavailableException}, never an error for the caller of
 * the API: the service answers from MongoDB then. The answer is read as maps, so that a field that Elasticsearch adds breaks nothing.
 */
public class ElasticsearchSearch implements WallpaperSearch {

    private static final Logger LOG = LoggerFactory.getLogger(ElasticsearchSearch.class);

    private final HttpClient http;
    private final URI searchUri;
    private final SearchProperties properties;
    private final CircuitBreaker breaker;
    private final Semaphore bulkhead;
    private final JsonMapper mapper;

    public ElasticsearchSearch(SearchProperties properties, JsonMapper mapper, CircuitBreaker breaker) {
        this.properties = properties;
        this.mapper = mapper;
        this.breaker = breaker;
        this.bulkhead = new Semaphore(properties.bulkhead());
        String url = properties.url();
        String base = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.searchUri = URI.create(base + "/" + properties.index() + "/_search");
        this.http = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public SearchHits search(SearchQuery query) {
        if (!bulkhead.tryAcquire()) {
            throw new SearchUnavailableException("too many searches at once");
        }
        try {
            return call(query);
        } finally {
            bulkhead.release();
        }
    }

    private SearchHits call(SearchQuery query) {
        if (!breaker.allow()) {
            throw new SearchUnavailableException("the circuit breaker of Elasticsearch is open");
        }
        String body = mapper.writeValueAsString(SearchQueries.body(query));
        HttpRequest request = HttpRequest.newBuilder(searchUri)
                .timeout(properties.requestTimeout())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        String failure = "no try";
        for (int attempt = 0; attempt <= properties.retries(); attempt++) {
            try {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                int status = response.statusCode();
                if (status == 200) {
                    SearchHits hits = parse(response.body(), query);
                    breaker.success();
                    return hits;
                }
                failure = "status " + status;
                if (status != 429 && status < 500) {
                    break; // the index or the query is wrong: asking again gives the same
                }
            } catch (IOException e) {
                failure = e.getClass().getSimpleName();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failure = "interrupted";
                break;
            } catch (UnreadableAnswerException e) {
                failure = "an answer that is not a search result";
                break;
            }
        }
        breaker.failure();
        LOG.warn("Elasticsearch cannot answer a search ({}), the fallback is used", failure);
        throw new SearchUnavailableException("Elasticsearch: " + failure);
    }

    /** The ids in the order of the hits, the total, and one facet per key that was asked for (a key without buckets has an empty list). */
    private SearchHits parse(String body, SearchQuery query) {
        try {
            Map<?, ?> json = mapper.readValue(body, Map.class);
            Map<?, ?> hits = (Map<?, ?>) json.get("hits");
            List<String> ids = new ArrayList<>();
            for (Object hit : (List<?>) hits.get("hits")) {
                ids.add(String.valueOf(((Map<?, ?>) hit).get("_id")));
            }
            long total = ((Number) ((Map<?, ?>) hits.get("total")).get("value")).longValue();
            Map<?, ?> aggregations = json.get("aggregations") instanceof Map<?, ?> map ? map : Map.of();
            List<SearchHits.Facet> facets = new ArrayList<>();
            for (String key : query.facets()) {
                facets.add(new SearchHits.Facet(key, buckets(aggregations.get(key))));
            }
            return new SearchHits(List.copyOf(ids), total, List.copyOf(facets));
        } catch (RuntimeException e) {
            throw new UnreadableAnswerException(e);
        }
    }

    private static List<SearchHits.Bucket> buckets(Object aggregation) {
        List<SearchHits.Bucket> buckets = new ArrayList<>();
        if (aggregation instanceof Map<?, ?> map && map.get("buckets") instanceof List<?> list) {
            for (Object item : list) {
                Map<?, ?> bucket = (Map<?, ?>) item;
                long count = ((Number) bucket.get("doc_count")).longValue();
                buckets.add(new SearchHits.Bucket(String.valueOf(bucket.get("key")), count));
            }
        }
        return buckets;
    }

    /** Internal: a 200 whose body is not what a search answers with. */
    private static final class UnreadableAnswerException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        UnreadableAnswerException(Throwable cause) {
            super(cause);
        }
    }
}
