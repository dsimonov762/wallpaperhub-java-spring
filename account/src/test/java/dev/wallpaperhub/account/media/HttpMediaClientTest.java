package dev.wallpaperhub.account.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The REST client to media-service against a small local server that answers like it: the asset, the error codes, the breaker. */
class HttpMediaClientTest {

    private static final String ASSET = "ast_01HXZ3Q8K5N2V7B9C4D6F8G0JM";
    private static final String TOKEN = "Bearer secret-token-value";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private final List<String> seenAuthorization = new CopyOnWriteArrayList<>();
    private final List<String> seenPath = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile String body = ready();
    private final AtomicLong nanos = new AtomicLong();

    private static String ready() {
        return """
                {"id":"ast_01HXZ3Q8K5N2V7B9C4D6F8G0JM","ownerId":"00000000-0000-4000-8000-000000000001",
                 "purpose":"AVATAR","status":"READY","contentType":"image/png","sizeBytes":1000,"palette":[],
                 "variants":[
                   {"kind":"48","url":"http://cdn/a/48.webp","width":48,"height":48,"format":"webp","sizeBytes":1},
                   {"kind":"512","url":"http://cdn/a/512.webp","width":512,"height":512,"format":"webp","sizeBytes":3},
                   {"kind":"128","url":"http://cdn/a/128.webp","width":128,"height":128,"format":"webp","sizeBytes":2}],
                 "createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z"}
                """;
    }

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            seenAuthorization.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            seenPath.add(exchange.getRequestURI().getPath());
            byte[] bytes = (status == 200 ? body : "{}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private HttpMediaClient client() {
        MediaProperties properties = new MediaProperties(
                "http://localhost:" + server.getAddress().getPort() + "/",
                Duration.ofSeconds(1),
                Duration.ofSeconds(2),
                3,
                Duration.ofSeconds(10));
        return new HttpMediaClient(properties, JSON, new CircuitBreaker(3, Duration.ofSeconds(10), nanos::get));
    }

    private static void assertProblem(Runnable call, int status, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(AppException.class, e -> {
            assertThat(e.status()).isEqualTo(status);
            assertThat(e.code()).isEqualTo(code);
            assertThat(e.getMessage()).doesNotContain("secret-token-value");
        });
    }

    @Test
    void readsTheAssetAndPicksTheLargestVariant() {
        MediaAsset asset = client().asset(ASSET, TOKEN);

        assertThat(asset.id()).isEqualTo(ASSET);
        assertThat(asset.ownerId()).isEqualTo("00000000-0000-4000-8000-000000000001");
        assertThat(asset.purpose()).isEqualTo("AVATAR");
        assertThat(asset.rejected()).isFalse();
        assertThat(asset.largestVariantUrl()).isEqualTo("http://cdn/a/512.webp");
    }

    @Test
    void forwardsTheCallersTokenToTheApiPath() {
        client().asset(ASSET, TOKEN);

        assertThat(seenAuthorization).containsExactly(TOKEN);
        assertThat(seenPath).containsExactly("/api/v1/media/" + ASSET);
    }

    @Test
    void anAssetThatIsStillProcessingHasNoUrlYet() {
        body = """
                {"id":"ast_01HXZ3Q8K5N2V7B9C4D6F8G0JM","ownerId":"x","purpose":"AVATAR","status":"PROCESSING",
                 "contentType":"image/png","sizeBytes":1,"palette":[],"variants":[],
                 "createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z"}
                """;

        MediaAsset asset = client().asset(ASSET, TOKEN);

        assertThat(asset.status()).isEqualTo("PROCESSING");
        assertThat(asset.largestVariantUrl()).isNull();
    }

    @Test
    void aRejectedAssetIsRecognised() {
        body = ready().replace("\"READY\"", "\"REJECTED\"");

        assertThat(client().asset(ASSET, TOKEN).rejected()).isTrue();
    }

    @Test
    void mediaAnswersAreTurnedIntoTheProblemCodesOfTheContract() {
        HttpMediaClient client = client();

        status = 404;
        assertProblem(() -> client.asset(ASSET, TOKEN), 404, "media.asset-not-found");
        status = 403;
        assertProblem(() -> client.asset(ASSET, TOKEN), 403, "media.asset-not-owned");
    }

    @Test
    void aMediaServiceThatFailsIsA503AndCountsTowardsTheBreaker() {
        HttpMediaClient client = client();
        status = 500;

        for (int i = 0; i < 3; i++) {
            assertProblem(() -> client.asset(ASSET, TOKEN), 503, "upstream.unavailable");
        }
        assertThat(requests).hasValue(3);

        // the circuit is open: the answer is the same 503, and media is not asked
        assertProblem(() -> client.asset(ASSET, TOKEN), 503, "upstream.unavailable");
        assertThat(requests).hasValue(3);

        // after the open time one call goes through; media is back, so the circuit closes
        status = 200;
        nanos.set(Duration.ofSeconds(10).toNanos());
        assertThat(client.asset(ASSET, TOKEN).id()).isEqualTo(ASSET);
        assertThat(client.asset(ASSET, TOKEN).id()).isEqualTo(ASSET);
        assertThat(requests).hasValue(5);
    }

    @Test
    void aTokenThatMediaRefusesIsNotTheCallersProblem() {
        status = 401;

        assertProblem(() -> client().asset(ASSET, TOKEN), 503, "upstream.unavailable");
    }

    @Test
    void notAnswersAtAllIsA503() {
        HttpMediaClient client = client();
        server.stop(0);

        assertProblem(() -> client.asset(ASSET, TOKEN), 503, "upstream.unavailable");
    }

    @Test
    void aBodyThatIsNotAnAssetIsA503() {
        body = "[1,2,3]";

        assertProblem(() -> client().asset(ASSET, TOKEN), 503, "upstream.unavailable");
    }
}
