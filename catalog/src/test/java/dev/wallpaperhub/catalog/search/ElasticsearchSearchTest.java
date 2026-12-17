package dev.wallpaperhub.catalog.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The client against a small local server that answers like Elasticsearch (or does not). */
class ElasticsearchSearchTest {

    private static final String FOUND = "{\"took\":3,\"timed_out\":false,\"_shards\":{\"total\":1},"
            + "\"hits\":{\"total\":{\"value\":42,\"relation\":\"eq\"},\"max_score\":null,\"hits\":["
            + "{\"_index\":\"wallpapers-v1\",\"_id\":\"wp_b\",\"_score\":2.5,\"sort\":[2.5,1]},"
            + "{\"_index\":\"wallpapers-v1\",\"_id\":\"wp_a\",\"_score\":1.5,\"sort\":[1.5,1]}]},"
            + "\"aggregations\":{\"CATEGORY\":{\"doc_count_error_upper_bound\":0,\"sum_other_doc_count\":0,"
            + "\"buckets\":[{\"key\":\"NATURE\",\"doc_count\":30},{\"key\":\"SPACE\",\"doc_count\":12}]}}}";

    private static final SearchQuery QUERY =
            new SearchQuery("misty", false, null, List.of(), List.of("CATEGORY", "TAG"), 0, 20);

    private HttpServer elasticsearch;
    private final AtomicInteger calls = new AtomicInteger();
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    /** The status of the first call, of the second, ...; the last one stays. */
    private volatile List<Integer> script = List.of(200);

    private volatile String answer = FOUND;
    private volatile CountDownLatch entered = new CountDownLatch(0);
    private volatile CountDownLatch release = new CountDownLatch(0);

    @BeforeEach
    void start() throws IOException {
        elasticsearch = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        elasticsearch.createContext("/", this::handle);
        elasticsearch.start();
    }

    @AfterEach
    void stop() {
        release.countDown();
        elasticsearch.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        int call = calls.getAndIncrement();
        paths.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
        bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        entered.countDown();
        try {
            release.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        int status = script.get(Math.min(call, script.size() - 1));
        byte[] bytes = (status == 200 ? answer : "{}").getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private ElasticsearchSearch client(int retries, int bulkhead, int threshold, Duration requestTimeout) {
        String url = "http://localhost:" + elasticsearch.getAddress().getPort();
        Duration open = Duration.ofSeconds(10);
        Duration connect = Duration.ofSeconds(1);
        SearchProperties properties =
                new SearchProperties(url, "wallpapers", connect, requestTimeout, retries, bulkhead, threshold, open);
        CircuitBreaker breaker = new CircuitBreaker(threshold, open, System::nanoTime);
        return new ElasticsearchSearch(properties, JsonMapper.builder().build(), breaker);
    }

    private ElasticsearchSearch client() {
        return client(1, 20, 5, Duration.ofSeconds(2));
    }

    @Test
    void readsTheIdsInOrderTheTotalAndTheFacetsAndIgnoresWhatItDoesNotKnow() {
        SearchHits hits = client().search(QUERY);

        assertThat(hits.ids()).containsExactly("wp_b", "wp_a");
        assertThat(hits.total()).isEqualTo(42);
        assertThat(hits.facets()).hasSize(2);
        SearchHits.Facet category = hits.facets().get(0);
        assertThat(category.key()).isEqualTo("CATEGORY");
        assertThat(category.buckets())
                .containsExactly(new SearchHits.Bucket("NATURE", 30), new SearchHits.Bucket("SPACE", 12));
        assertThat(hits.facets().get(1)).isEqualTo(new SearchHits.Facet("TAG", List.of()));
    }

    @Test
    void postsTheQueryToTheSearchOfTheAlias() {
        client().search(QUERY);

        assertThat(paths).containsExactly("POST /wallpapers/_search");
        JsonNode sent = JsonMapper.builder().build().readTree(bodies.get(0));
        assertThat(sent.at("/query/function_score/query/bool/must/0/multi_match/query")
                        .asString())
                .isEqualTo("misty");
        assertThat(sent.at("/aggs/TAG/terms/field").asString()).isEqualTo("tags");
    }

    @Test
    void aSearchWithoutHitsIsAnEmptyPageWithItsTotal() {
        answer = "{\"hits\":{\"total\":{\"value\":0,\"relation\":\"eq\"},\"hits\":[]}}";

        SearchHits hits = client().search(QUERY);

        assertThat(hits.ids()).isEmpty();
        assertThat(hits.total()).isZero();
        assertThat(hits.facets()).hasSize(2);
    }

    @Test
    void aCallThatGotA5xxIsTriedOnceMoreAndThenAnswers() {
        script = List.of(503, 200);

        SearchHits hits = client().search(QUERY);

        assertThat(hits.ids()).containsExactly("wp_b", "wp_a");
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void tooManyRequestsIsTriedOnceMoreToo() {
        script = List.of(429, 200);

        SearchHits hits = client().search(QUERY);

        assertThat(hits.total()).isEqualTo(42);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void aServerThatKeepsFailingIsUnavailableAfterTheRetry() {
        script = List.of(500);

        Throwable failure = catchThrowable(() -> client().search(QUERY));

        assertThat(failure).isInstanceOf(SearchUnavailableException.class);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void aRefusedQueryIsNotTriedAgain() {
        script = List.of(400);

        Throwable failure = catchThrowable(() -> client().search(QUERY));

        assertThat(failure).isInstanceOf(SearchUnavailableException.class);
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void anAnswerThatIsNotASearchResultIsUnavailable() {
        answer = "not json";

        Throwable failure = catchThrowable(() -> client().search(QUERY));

        assertThat(failure).isInstanceOf(SearchUnavailableException.class);
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void aJsonAnswerWithoutHitsIsUnavailable() {
        answer = "{\"error\":\"nope\"}";

        Throwable failure = catchThrowable(() -> client().search(QUERY));

        assertThat(failure).isInstanceOf(SearchUnavailableException.class);
    }

    @Test
    void aServerThatIsNotThereIsUnavailable() {
        ElasticsearchSearch client = client();
        elasticsearch.stop(0);

        Throwable failure = catchThrowable(() -> client.search(QUERY));

        assertThat(failure).isInstanceOf(SearchUnavailableException.class);
    }

    @Test
    void aServerThatAnswersTooSlowlyIsUnavailable() {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);

        Throwable failure =
                catchThrowable(() -> client(0, 20, 5, Duration.ofMillis(300)).search(QUERY));

        assertThat(failure).isInstanceOf(SearchUnavailableException.class);
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void theBreakerOpensAfterTheThresholdAndThenNothingIsSent() {
        script = List.of(500);
        ElasticsearchSearch client = client(0, 20, 3, Duration.ofSeconds(2));
        for (int i = 0; i < 3; i++) {
            Throwable failure = catchThrowable(() -> client.search(QUERY));
            assertThat(failure).isInstanceOf(SearchUnavailableException.class);
        }

        Throwable refused = catchThrowable(() -> client.search(QUERY));

        assertThat(refused).isInstanceOf(SearchUnavailableException.class);
        assertThat(calls.get()).isEqualTo(3);
    }

    @Test
    void moreSearchesAtOnceThanTheBulkheadAllowsAreRefusedAtOnce() throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        ElasticsearchSearch client = client(0, 1, 5, Duration.ofSeconds(4));
        Thread slow = new Thread(() -> client.search(QUERY));
        slow.start();
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

        Throwable refused = catchThrowable(() -> client.search(QUERY));

        assertThat(refused).isInstanceOf(SearchUnavailableException.class);
        release.countDown();
        slow.join(5000);
        assertThat(calls.get()).isEqualTo(1);
    }
}
