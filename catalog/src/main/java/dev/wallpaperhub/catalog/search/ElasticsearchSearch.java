package dev.wallpaperhub.catalog.search;

import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * The search over Elasticsearch's REST API (see {@link ElasticsearchHttp} for the time limit, the retry, the bulkhead and the breaker).
 * Anything that is not a usable result is a {@link SearchUnavailableException}, never an error for the caller of the API: the service
 * answers from MongoDB then. The answer is read as maps, so that a field that Elasticsearch adds breaks nothing.
 */
public class ElasticsearchSearch implements WallpaperSearch {

    private final ElasticsearchHttp http;
    private final String path;
    private final JsonMapper mapper;

    public ElasticsearchSearch(SearchProperties properties, JsonMapper mapper, CircuitBreaker breaker) {
        this.mapper = mapper;
        this.http = new ElasticsearchHttp(properties, breaker);
        this.path = "/" + properties.index() + "/_search";
    }

    @Override
    public SearchHits search(SearchQuery query) {
        String body = mapper.writeValueAsString(SearchQueries.body(query));
        return http.post(path, "application/json", body, "a search", answer -> parse(answer, query));
    }

    /** The ids in the order of the hits, the total, and one facet per key that was asked for (a key without buckets has an empty list). */
    private SearchHits parse(String body, SearchQuery query) {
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
}
