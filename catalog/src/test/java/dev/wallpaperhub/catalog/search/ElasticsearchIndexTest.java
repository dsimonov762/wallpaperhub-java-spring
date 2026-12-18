package dev.wallpaperhub.catalog.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.wallpaperhub.catalog.search.WallpaperIndex.Change;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The writes against a small local server that answers like Elasticsearch (or does not). */
class ElasticsearchIndexTest {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final String ALL_OK = "{\"took\":2,\"errors\":false,\"items\":[]}";

    private HttpServer elasticsearch;
    private final AtomicInteger calls = new AtomicInteger();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final List<String> contentTypes = new CopyOnWriteArrayList<>();
    private volatile List<Integer> script = List.of(200);
    private volatile String answer = ALL_OK;
    /** When not empty: the answer of the first call, of the second, ...; the last one stays. */
    private volatile List<String> answers = List.of();

    @BeforeEach
    void start() throws IOException {
        elasticsearch = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        elasticsearch.createContext("/", this::handle);
        elasticsearch.start();
    }

    @AfterEach
    void stop() {
        elasticsearch.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        int call = calls.getAndIncrement();
        requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
        contentTypes.add(exchange.getRequestHeaders().getFirst("Content-Type"));
        bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        int status = script.get(Math.min(call, script.size() - 1));
        String ok = answers.isEmpty() ? answer : answers.get(Math.min(call, answers.size() - 1));
        byte[] bytes = (status == 200 ? ok : "{}").getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private ElasticsearchIndex index(int threshold) {
        String url = "http://localhost:" + elasticsearch.getAddress().getPort();
        Duration open = Duration.ofSeconds(10);
        Duration connect = Duration.ofSeconds(1);
        Duration request = Duration.ofSeconds(2);
        SearchProperties properties = new SearchProperties(url, "wallpapers", connect, request, 1, 20, threshold, open);
        CircuitBreaker breaker = new CircuitBreaker(threshold, open, System::nanoTime);
        return new ElasticsearchIndex(properties, MAPPER, breaker);
    }

    private static Change upsert(String id, String title) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("title", title);
        document.put("status", "PUBLISHED");
        return Change.upsert(id, document);
    }

    private static String item(String action, String id, int status, String error) {
        String type = error == null ? "" : ",\"error\":{\"type\":\"" + error + "\",\"reason\":\"r\"}";
        return "{\"" + action + "\":{\"_id\":\"" + id + "\",\"status\":" + status + type + "}}";
    }

    private static String errors(String... items) {
        return "{\"took\":2,\"errors\":true,\"items\":[" + String.join(",", items) + "]}";
    }

    @Test
    void theChangesAreOneBulkRequestOfNewlineDelimitedJson() {
        ElasticsearchIndex index = index(5);

        index.apply(List.of(upsert("wp_a", "Misty"), Change.delete("wp_b")));

        assertThat(requests).containsExactly("POST /wallpapers/_bulk");
        assertThat(contentTypes).containsExactly("application/x-ndjson");
        String[] lines = bodies.get(0).split("\n");
        assertThat(lines).hasSize(3);
        assertThat(bodies.get(0)).endsWith("\n");
        assertThat(MAPPER.readTree(lines[0]).at("/index/_id").asString()).isEqualTo("wp_a");
        assertThat(MAPPER.readTree(lines[1]).get("title").asString()).isEqualTo("Misty");
        assertThat(MAPPER.readTree(lines[2]).at("/delete/_id").asString()).isEqualTo("wp_b");
    }

    @Test
    void noChangesSendNothing() {
        assertThat(index(5).apply(List.of())).isEmpty();

        assertThat(calls.get()).isZero();
    }

    @Test
    void everythingAcceptedIsNothingToTryAgain() {
        assertThat(index(5).apply(List.of(upsert("wp_a", "Misty")))).isEmpty();
    }

    @Test
    void aDeleteOfAWallpaperThatIsNotInTheIndexIsFine() {
        answer = errors(item("delete", "wp_b", 404, null), item("index", "wp_a", 201, null));

        assertThat(index(5).apply(List.of(Change.delete("wp_b"), upsert("wp_a", "x"))))
                .isEmpty();
    }

    @Test
    void anItemThatIsBusyOrFailingIsReturnedAndTheRestIsNot() {
        answer = errors(
                item("index", "wp_a", 429, "es_rejected_execution_exception"),
                item("index", "wp_b", 201, null),
                item("delete", "wp_c", 503, "unavailable_shards_exception"));

        List<Change> changes = List.of(upsert("wp_a", "a"), upsert("wp_b", "b"), Change.delete("wp_c"));

        assertThat(index(5).apply(changes)).containsExactlyInAnyOrder("wp_a", "wp_c");
    }

    @Test
    void aDocumentThatTheMappingRefusesIsNotTriedAgain() {
        answer = errors(item("index", "wp_a", 400, "strict_dynamic_mapping_exception"));

        assertThat(index(5).apply(List.of(upsert("wp_a", "a")))).isEmpty();
    }

    @Test
    void aRequestThatGotA5xxIsTriedOnceMoreAndThenWorks() {
        script = List.of(503, 200);

        assertThat(index(5).apply(List.of(upsert("wp_a", "a")))).isEmpty();
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void aRequestThatKeepsFailingIsUnavailable() {
        script = List.of(500);

        Throwable failure = catchThrowable(() -> index(5).apply(List.of(upsert("wp_a", "a"))));

        assertThat(failure).isInstanceOf(SearchUnavailableException.class);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void anAnswerThatIsNotABulkResultIsUnavailable() {
        answer = "not json";

        Throwable failure = catchThrowable(() -> index(5).apply(List.of(upsert("wp_a", "a"))));

        assertThat(failure).isInstanceOf(SearchUnavailableException.class);
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void theBreakerOfTheWritesOpensAndThenNothingIsSent() {
        script = List.of(400);
        ElasticsearchIndex index = index(2);
        List<Change> changes = List.of(upsert("wp_a", "a"));
        for (int i = 0; i < 2; i++) {
            Throwable failure = catchThrowable(() -> index.apply(changes));
            assertThat(failure).isInstanceOf(SearchUnavailableException.class);
        }

        Throwable refused = catchThrowable(() -> index.apply(changes));

        assertThat(refused).isInstanceOf(SearchUnavailableException.class);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void theWallpapersOfAnAuthorAreDeletedByOneQuery() {
        answer = "{\"took\":3,\"timed_out\":false,\"deleted\":4,\"failures\":[]}";

        long deleted = index(5).deleteByAuthor("author-1");

        assertThat(deleted).isEqualTo(4);
        assertThat(requests).containsExactly("POST /wallpapers/_delete_by_query?conflicts=proceed&refresh=true");
        JsonNode sent = MAPPER.readTree(bodies.get(0));
        assertThat(sent.at("/query/term/authorId").asString()).isEqualTo("author-1");
    }

    @Test
    void aDeleteByQueryThatHadFailuresIsUnavailableSoThatItIsTriedAgain() {
        answer = "{\"deleted\":1,\"failures\":[{\"cause\":{\"type\":\"x\"}}]}";

        Throwable failure = catchThrowable(() -> index(5).deleteByAuthor("author-1"));

        assertThat(failure).isInstanceOf(SearchUnavailableException.class);
    }

    @Test
    void whatTheIndexHoldsIsReadByIdsAndAnIdThatIsNotThereIsMissing() {
        answer = "{\"docs\":[{\"_id\":\"wp_a\",\"found\":true,\"_source\":{\"title\":\"Misty\",\"favoriteCount\":3}},"
                + "{\"_id\":\"wp_b\",\"found\":false}]}";

        Map<String, Map<String, Object>> found = index(5).fetch(List.of("wp_a", "wp_b"));

        assertThat(found).containsOnlyKeys("wp_a");
        assertThat(found.get("wp_a")).containsEntry("title", "Misty").containsEntry("favoriteCount", 3);
        assertThat(requests).containsExactly("POST /wallpapers/_mget");
        assertThat(MAPPER.readTree(bodies.get(0)).get("ids").size()).isEqualTo(2);
    }

    @Test
    void noIdsAreNoRequest() {
        assertThat(index(5).fetch(List.of())).isEmpty();

        assertThat(calls.get()).isZero();
    }

    private static String page(String scrollId, String... ids) {
        List<String> hits =
                Arrays.stream(ids).map(id -> "{\"_id\":\"" + id + "\"}").toList();
        return "{\"_scroll_id\":\"" + scrollId + "\",\"hits\":{\"hits\":[" + String.join(",", hits) + "]}}";
    }

    @Test
    void everyIdIsHandedOverPageByPageAndTheScrollIsCleared() {
        answers = List.of(page("s1", "wp_a", "wp_b"), page("s2", "wp_c"), page("s3"), "{\"succeeded\":true}");
        List<List<String>> seen = new ArrayList<>();

        index(5).forEachId(2, seen::add);

        assertThat(seen).containsExactly(List.of("wp_a", "wp_b"), List.of("wp_c"));
        assertThat(requests)
                .containsExactly(
                        "POST /wallpapers/_search?scroll=1m",
                        "POST /_search/scroll",
                        "POST /_search/scroll",
                        "DELETE /_search/scroll");
        JsonNode first = MAPPER.readTree(bodies.get(0));
        assertThat(first.get("size").asInt()).isEqualTo(2);
        assertThat(first.get("_source").asBoolean()).isFalse();
        JsonNode next = MAPPER.readTree(bodies.get(1));
        assertThat(next.get("scroll_id").asString()).isEqualTo("s1");
        assertThat(MAPPER.readTree(bodies.get(3)).get("scroll_id").asString()).isEqualTo("s3");
    }

    @Test
    void anIndexWithoutDocumentsHandsOverNothing() {
        answers = List.of(page("s1"), "{}");
        List<List<String>> seen = new ArrayList<>();

        index(5).forEachId(100, seen::add);

        assertThat(seen).isEmpty();
    }

    @Test
    void aScrollThatCannotBeClearedIsNoError() {
        answers = List.of(page("s1", "wp_a"), page("s2"), "{}");
        script = List.of(200, 200, 500);
        List<List<String>> seen = new ArrayList<>();

        index(5).forEachId(10, seen::add);

        assertThat(seen).containsExactly(List.of("wp_a"));
    }

    @Test
    void aScanThatFailsInTheMiddleIsUnavailableAndTheScrollIsStillCleared() {
        answers = List.of(page("s1", "wp_a"), "{}");
        script = List.of(200, 500, 500, 200);

        Throwable failure = catchThrowable(() -> index(5).forEachId(10, ids -> {}));

        assertThat(failure).isInstanceOf(SearchUnavailableException.class);
        assertThat(requests.get(requests.size() - 1)).startsWith("DELETE");
    }
}
