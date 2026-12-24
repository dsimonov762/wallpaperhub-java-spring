package dev.wallpaperhub.notification.digest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.wallpaperhub.notification.TokenServer;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The call to catalog against a small local server that answers like catalog-service. */
class HttpTrendingWallpapersTest {

    private static String page() {
        List<String> items = List.of(
                wallpaper("wp_1", "Misty Pines", "alice", "Alice A."),
                wallpaper("wp_2", "Blaue Stunde", "bob", ""),
                wallpaper("wp_3", "  ", "bob", "Bob"),
                "{\"id\":\"wp_4\",\"author\":{\"username\":\"bob\"}}",
                wallpaper("wp_5", "Dune", "carol", "Carol"));
        return "{\"page\":0,\"totalItems\":5,\"items\":[" + String.join(",", items) + "]}";
    }

    private TokenServer tokens;
    private HttpServer catalog;
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    private final List<String> queries = new CopyOnWriteArrayList<>();
    private volatile int failuresFirst;
    private volatile int status = 200;
    private volatile String body = page();

    @BeforeEach
    void start() throws IOException {
        tokens = new TokenServer();
        catalog = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        catalog.createContext("/api/v1/wallpapers", this::handle);
        catalog.start();
    }

    @AfterEach
    void stop() {
        catalog.stop(0);
        tokens.close();
    }

    private static String wallpaper(String id, String title, String username, String displayName) {
        String author = "{\"id\":\"u\",\"username\":\"" + username + "\",\"displayName\":\"" + displayName + "\"}";
        return "{\"id\":\"" + id + "\",\"title\":\"" + title + "\",\"somethingNew\":true,\"author\":" + author + "}";
    }

    private void handle(HttpExchange exchange) throws IOException {
        authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
        queries.add(exchange.getRequestURI().getRawQuery());
        int answer = queries.size() <= failuresFirst ? 503 : status;
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(answer, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private HttpTrendingWallpapers client(String baseUrl) {
        Duration connect = Duration.ofSeconds(1);
        Duration request = Duration.ofSeconds(2);
        Duration open = Duration.ofSeconds(10);
        CatalogProperties properties = new CatalogProperties(baseUrl, connect, request, 2, 3, open);
        CircuitBreaker breaker = new CircuitBreaker(3, open, System::nanoTime);
        return new HttpTrendingWallpapers(
                properties, tokens.credentials(), JsonMapper.builder().build(), breaker);
    }

    private HttpTrendingWallpapers client() {
        return client("http://localhost:" + catalog.getAddress().getPort());
    }

    @Test
    void asksForTheMostFavoritedWithTheTokenOfTheServiceAndReadsTheTitleAndTheAuthor() {
        List<DigestItem> items = client().top(5);

        assertThat(authorizations).containsExactly("Bearer t1");
        assertThat(queries).containsExactly("sort=favoriteCount,desc&size=5");
        assertThat(items)
                .containsExactly(
                        new DigestItem("Misty Pines", "Alice A."),
                        new DigestItem("Blaue Stunde", "bob"),
                        new DigestItem("Dune", "Carol"));
    }

    @Test
    void neverReturnsMoreThanAsked() {
        assertThat(client().top(2)).hasSize(2);
    }

    @Test
    void aServerErrorIsTriedAgainAndTheThirdTryCounts() {
        failuresFirst = 2;

        List<DigestItem> items = client().top(5);

        assertThat(items).hasSize(3);
        assertThat(queries).hasSize(3);
    }

    @Test
    void aServerThatKeepsFailingIsAnUnavailableCatalogAfterTheRetries() {
        status = 500;

        Throwable failure = catchThrowable(() -> client().top(5));

        assertThat(((AppException) failure).status()).isEqualTo(503);
        assertThat(queries).hasSize(3);
    }

    @Test
    void aRefusalIsNotTriedAgainAndTheBreakerOpensAfterTheThreshold() {
        status = 403;
        HttpTrendingWallpapers client = client();
        for (int i = 0; i < 3; i++) {
            Throwable failure = catchThrowable(() -> client.top(5));
            assertThat(((AppException) failure).status()).isEqualTo(503);
        }

        Throwable refused = catchThrowable(() -> client.top(5));

        assertThat(((AppException) refused).status()).isEqualTo(503);
        assertThat(queries).hasSize(3);
    }

    @Test
    void aRefusedTokenMakesTheNextCallFetchANewOne() {
        status = 401;
        HttpTrendingWallpapers client = client();

        var _ = catchThrowable(() -> client.top(5));
        var _ = catchThrowable(() -> client.top(5));

        assertThat(tokens.calls()).isEqualTo(2);
    }

    @Test
    void anAnswerThatIsNotAPageIsAnUnavailableCatalog() {
        body = "not json";

        Throwable failure = catchThrowable(() -> client().top(5));

        assertThat(((AppException) failure).status()).isEqualTo(503);
    }

    @Test
    void aMissingAddressIsAnUnavailableCatalogAndNoCall() {
        Throwable failure = catchThrowable(() -> client("").top(5));

        assertThat(((AppException) failure).status()).isEqualTo(503);
        assertThat(queries).isEmpty();
    }

    @Test
    void aServerThatIsNotThereIsAnUnavailableCatalog() {
        String address = "http://localhost:" + catalog.getAddress().getPort();
        catalog.stop(0);

        Throwable failure = catchThrowable(() -> client(address).top(5));

        assertThat(((AppException) failure).status()).isEqualTo(503);
    }
}
