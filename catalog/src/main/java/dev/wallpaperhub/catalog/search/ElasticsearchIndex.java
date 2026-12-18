package dev.wallpaperhub.catalog.search;

import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * The writes to the index over Elasticsearch's REST API: {@code _bulk} for the changes of wallpapers and {@code _delete_by_query} for the
 * wallpapers of a deleted author (see {@link ElasticsearchHttp} for the time limit, the retry, the bulkhead and the breaker; the breaker
 * is not the one of the search). The documents are written to the alias {@code catalog.search.index}. The answers are read as maps.
 */
public class ElasticsearchIndex implements WallpaperIndex {

    private static final Logger LOG = LoggerFactory.getLogger(ElasticsearchIndex.class);
    private static final String SCROLL = "1m";

    private final ElasticsearchHttp http;
    private final String index;
    private final JsonMapper mapper;

    public ElasticsearchIndex(SearchProperties properties, JsonMapper mapper, CircuitBreaker breaker) {
        this.mapper = mapper;
        this.http = new ElasticsearchHttp(properties, breaker);
        this.index = properties.index();
    }

    @Override
    public Set<String> apply(List<Change> changes) {
        if (changes.isEmpty()) {
            return Set.of();
        }
        StringBuilder lines = new StringBuilder();
        for (Change change : changes) {
            String action = change.document() == null ? "delete" : "index";
            lines.append(mapper.writeValueAsString(Map.of(action, Map.of("_id", change.id()))))
                    .append('\n');
            if (change.document() != null) {
                lines.append(mapper.writeValueAsString(change.document())).append('\n');
            }
        }
        String path = "/" + index + "/_bulk";
        return http.post(path, "application/x-ndjson", lines.toString(), "a bulk write", this::refused);
    }

    /** The ids of the items that may work later; the others that failed are logged here. */
    private Set<String> refused(String body) {
        Map<?, ?> json = mapper.readValue(body, Map.class);
        Set<String> again = new LinkedHashSet<>();
        if (!Boolean.TRUE.equals(json.get("errors"))) {
            return again;
        }
        for (Object entry : (List<?>) json.get("items")) {
            Map<?, ?> item = (Map<?, ?>) ((Map<?, ?>) entry).values().iterator().next();
            int status = ((Number) item.get("status")).intValue();
            String id = String.valueOf(item.get("_id"));
            boolean deleted = ((Map<?, ?>) entry).containsKey("delete");
            if (status < 300 || (deleted && status == 404)) {
                continue;
            }
            if (status == 429 || status >= 500) {
                again.add(id);
            } else {
                LOG.error("Elasticsearch refuses the wallpaper {} for good: {}", id, reason(item));
            }
        }
        return again;
    }

    private static String reason(Map<?, ?> item) {
        if (item.get("error") instanceof Map<?, ?> error) {
            return error.get("type") + ": " + error.get("reason");
        }
        return "status " + item.get("status");
    }

    @Override
    public Map<String, Map<String, Object>> fetch(Collection<String> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        String body = mapper.writeValueAsString(Map.of("ids", List.copyOf(ids)));
        return http.post("/" + index + "/_mget", "application/json", body, "a multi get", this::documents);
    }

    private Map<String, Map<String, Object>> documents(String body) {
        Map<String, Map<String, Object>> found = new LinkedHashMap<>();
        for (Object entry : (List<?>) mapper.readValue(body, Map.class).get("docs")) {
            Map<?, ?> doc = (Map<?, ?>) entry;
            if (Boolean.TRUE.equals(doc.get("found"))) {
                Map<String, Object> source = new LinkedHashMap<>();
                ((Map<?, ?>) doc.get("_source")).forEach((key, value) -> source.put(String.valueOf(key), value));
                found.put(String.valueOf(doc.get("_id")), source);
            }
        }
        return found;
    }

    @Override
    public void forEachId(int batch, Consumer<List<String>> sink) {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("size", batch);
        first.put("_source", false);
        first.put("sort", List.of("_doc"));
        first.put("query", Map.of("match_all", Map.of()));
        String path = "/" + index + "/_search?scroll=" + SCROLL;
        String body = mapper.writeValueAsString(first);
        String scrollId = null;
        try {
            Page page = http.post(path, "application/json", body, "a scan of the ids", this::page);
            scrollId = page.scrollId();
            while (!page.ids().isEmpty()) {
                sink.accept(page.ids());
                String next = mapper.writeValueAsString(Map.of("scroll", SCROLL, "scroll_id", scrollId));
                page = http.post("/_search/scroll", "application/json", next, "a scan of the ids", this::page);
                scrollId = page.scrollId();
            }
        } finally {
            if (scrollId != null) {
                clear(scrollId);
            }
        }
    }

    /** One page of a scroll: the ids and where to go on. */
    private record Page(String scrollId, List<String> ids) {}

    private Page page(String body) {
        Map<?, ?> json = mapper.readValue(body, Map.class);
        List<String> ids = new ArrayList<>();
        for (Object hit : (List<?>) ((Map<?, ?>) json.get("hits")).get("hits")) {
            ids.add(String.valueOf(((Map<?, ?>) hit).get("_id")));
        }
        return new Page(String.valueOf(json.get("_scroll_id")), ids);
    }

    /** Lets Elasticsearch free the scroll; if that fails it frees it itself after {@link #SCROLL}. */
    private void clear(String scrollId) {
        try {
            String body = mapper.writeValueAsString(Map.of("scroll_id", scrollId));
            http.delete("/_search/scroll", body, "the end of a scan", answer -> answer);
        } catch (RuntimeException e) {
            LOG.debug("the scroll is not cleared, it expires: {}", e.getMessage());
        }
    }

    @Override
    public long deleteByAuthor(String authorId) {
        Map<String, Object> query = Map.of("query", Map.of("term", Map.of("authorId", authorId)));
        String path = "/" + index + "/_delete_by_query?conflicts=proceed&refresh=true";
        return http.post(path, "application/json", mapper.writeValueAsString(query), "a delete by author", answer -> {
            Map<?, ?> json = mapper.readValue(answer, Map.class);
            if (json.get("failures") instanceof List<?> failures && !failures.isEmpty()) {
                throw new IllegalStateException("some documents could not be deleted");
            }
            return ((Number) json.get("deleted")).longValue();
        });
    }
}
