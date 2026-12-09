package dev.wallpaperhub.catalog.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.wallpaperhub.catalog.TokenServer;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The lookup of an asset against a small local server that answers like media-service. */
class HttpMediaClientTest {

    private static final String ASSET = "ast_00000000000000000000000001";
    private static final String READY = "{\"id\":\"" + ASSET + "\",\"ownerId\":\"u1\",\"purpose\":\"WALLPAPER\","
            + "\"status\":\"READY\",\"contentType\":\"image/png\",\"sizeBytes\":10,\"width\":3840,\"height\":2160,"
            + "\"blurhash\":\"LKO2\",\"palette\":[\"#2b3a2f\"],\"somethingNew\":true,"
            + "\"variants\":[{\"kind\":\"FULL\",\"url\":\"http://m/full.webp\",\"width\":3840,\"height\":2160}]}";

    private TokenServer tokens;
    private HttpServer media;
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile String body = READY;
    private volatile CountDownLatch entered = new CountDownLatch(0);
    private volatile CountDownLatch release = new CountDownLatch(0);

    @BeforeEach
    void start() throws IOException {
        tokens = new TokenServer();
        media = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        media.createContext("/api/v1/media", this::handle);
        media.start();
    }

    @AfterEach
    void stop() {
        release.countDown();
        media.stop(0);
        tokens.close();
    }

    private void handle(HttpExchange exchange) throws IOException {
        authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
        entered.countDown();
        try {
            release.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private HttpMediaClient client(int bulkhead) {
        String base = "http://localhost:" + media.getAddress().getPort();
        Duration connect = Duration.ofSeconds(1);
        Duration request = Duration.ofSeconds(2);
        Duration open = Duration.ofSeconds(10);
        MediaProperties properties = new MediaProperties(base, connect, request, bulkhead, 3, open);
        CircuitBreaker breaker = new CircuitBreaker(3, open, System::nanoTime);
        return new HttpMediaClient(
                properties, tokens.credentials(), JsonMapper.builder().build(), breaker);
    }

    @Test
    void readsTheAssetWithTheTokenOfTheServiceAndIgnoresFieldsItDoesNotKnow() {
        MediaAsset asset = client(20).asset(ASSET);

        assertThat(authorizations).containsExactly("Bearer t1");
        assertThat(asset.id()).isEqualTo(ASSET);
        assertThat(asset.ownerId()).isEqualTo("u1");
        assertThat(asset.purpose()).isEqualTo("WALLPAPER");
        assertThat(asset.ready()).isTrue();
        assertThat(asset.width()).isEqualTo(3840);
        assertThat(asset.height()).isEqualTo(2160);
        assertThat(asset.blurhash()).isEqualTo("LKO2");
        assertThat(asset.palette()).containsExactly("#2b3a2f");
        assertThat(asset.variants()).hasSize(1);
        assertThat(asset.variants().get(0).url()).isEqualTo("http://m/full.webp");
    }

    @Test
    void anAssetThatIsStillProcessingHasNoSizeYet() {
        body = "{\"id\":\"" + ASSET + "\",\"ownerId\":\"u1\",\"purpose\":\"WALLPAPER\","
                + "\"status\":\"PROCESSING\",\"palette\":[],\"variants\":[]}";

        MediaAsset asset = client(20).asset(ASSET);

        assertThat(asset.ready()).isFalse();
        assertThat(asset.width()).isNull();
        assertThat(asset.variants()).isEmpty();
    }

    @Test
    void anUnknownAssetIsA404WithTheCodeOfTheContract() {
        status = 404;
        body = "{}";

        Throwable failure = catchThrowable(() -> client(20).asset(ASSET));

        AppException problem = (AppException) failure;
        assertThat(problem.status()).isEqualTo(404);
        assertThat(problem.code()).isEqualTo("media.asset-not-found");
    }

    @Test
    void aServerErrorIsAnUnavailableMediaAndTheBreakerOpensAfterTheThreshold() {
        status = 500;
        body = "{}";
        HttpMediaClient client = client(20);
        for (int i = 0; i < 3; i++) {
            Throwable failure = catchThrowable(() -> client.asset(ASSET));
            assertThat(((AppException) failure).status()).isEqualTo(503);
        }

        Throwable refused = catchThrowable(() -> client.asset(ASSET));

        assertThat(((AppException) refused).status()).isEqualTo(503);
        assertThat(authorizations).hasSize(3);
    }

    @Test
    void aRefusedTokenMakesTheNextCallFetchANewOne() {
        status = 401;
        body = "{}";
        HttpMediaClient client = client(20);

        var _ = catchThrowable(() -> client.asset(ASSET));
        var _ = catchThrowable(() -> client.asset(ASSET));

        assertThat(tokens.calls()).isEqualTo(2);
    }

    @Test
    void anAnswerThatIsNotAnAssetIsAnUnavailableMedia() {
        body = "not json";

        Throwable failure = catchThrowable(() -> client(20).asset(ASSET));

        assertThat(((AppException) failure).status()).isEqualTo(503);
    }

    @Test
    void moreCallsAtOnceThanTheBulkheadAllowsAreRefusedAtOnce() throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        HttpMediaClient client = client(1);
        Thread slow = new Thread(() -> client.asset(ASSET));
        slow.start();
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

        Throwable refused = catchThrowable(() -> client.asset(ASSET));

        assertThat(((AppException) refused).status()).isEqualTo(503);
        release.countDown();
        slow.join(5000);
        assertThat(authorizations).hasSize(1);
    }
}
