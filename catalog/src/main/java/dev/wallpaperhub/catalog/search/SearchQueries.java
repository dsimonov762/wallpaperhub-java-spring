package dev.wallpaperhub.catalog.search;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The request bodies for {@code POST /wallpapers/_search}, as contracts/db-schema/elasticsearch/queries/ has them: the full-text query
 * (title^3, tags^2, description, fuzziness AUTO, a boost by the logarithm of {@code favoriteCount}, relevance then newest first) and the
 * title-prefix query of the autocomplete. Only {@code PUBLISHED} wallpapers are ever searched. No {@code _source}: the ids are enough.
 */
final class SearchQueries {

    static final int FACET_BUCKETS = 20;

    private SearchQueries() {}

    static Map<String, Object> body(SearchQuery query) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("from", query.page() * query.size());
        body.put("size", query.size());
        body.put("track_total_hits", true);
        body.put("_source", false);
        if (query.autocomplete()) {
            body.put("query", autocomplete(query));
            return body;
        }
        body.put("query", fullText(query));
        body.put("sort", List.of(Map.of("_score", "desc"), Map.of("createdAt", "desc")));
        Map<String, Object> aggregations = facets(query.facets());
        if (!aggregations.isEmpty()) {
            body.put("aggs", aggregations);
        }
        return body;
    }

    private static Map<String, Object> fullText(SearchQuery query) {
        Map<String, Object> match = new LinkedHashMap<>();
        match.put("query", query.text());
        match.put("type", "best_fields");
        match.put("fields", List.of("title^3", "tags^2", "description"));
        match.put("fuzziness", "AUTO");
        Map<String, Object> bool = new LinkedHashMap<>();
        bool.put("must", List.of(Map.of("multi_match", match)));
        bool.put("filter", filters(query));
        Map<String, Object> boost = new LinkedHashMap<>();
        boost.put("field", "favoriteCount");
        boost.put("modifier", "log1p");
        boost.put("factor", 0.2);
        boost.put("missing", 0);
        Map<String, Object> score = new LinkedHashMap<>();
        score.put("query", Map.of("bool", bool));
        score.put("field_value_factor", boost);
        score.put("boost_mode", "sum");
        return Map.of("function_score", score);
    }

    private static Map<String, Object> autocomplete(SearchQuery query) {
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("query", query.text());
        options.put("operator", "and");
        Map<String, Object> bool = new LinkedHashMap<>();
        bool.put("must", List.of(Map.of("match", Map.of("title.autocomplete", options))));
        bool.put("filter", filters(query));
        return Map.of("bool", bool);
    }

    /** Published, in the category, with all the tags: the same conditions as the list of MongoDB. */
    private static List<Object> filters(SearchQuery query) {
        List<Object> filters = new ArrayList<>();
        filters.add(Map.of("term", Map.of("status", "PUBLISHED")));
        if (query.category() != null) {
            filters.add(Map.of("term", Map.of("category", query.category())));
        }
        if (query.tags() != null) {
            for (String tag : query.tags()) {
                filters.add(Map.of("term", Map.of("tags", tag)));
            }
        }
        return filters;
    }

    private static Map<String, Object> facets(List<String> keys) {
        Map<String, Object> aggregations = new LinkedHashMap<>();
        for (String key : keys) {
            String field = "CATEGORY".equals(key) ? "category" : "tags";
            Map<String, Object> terms = Map.of("field", field, "size", FACET_BUCKETS);
            aggregations.put(key, Map.of("terms", terms));
        }
        return aggregations;
    }
}
