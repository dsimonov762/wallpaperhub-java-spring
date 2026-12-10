package dev.wallpaperhub.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.sun.net.httpserver.HttpExchange;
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
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The token of the service itself, against a small local server that answers like the token endpoint of Keycloak. */
class ClientCredentialsTest {

    private static final long SECOND = 1_000_000_000L;

    private HttpServer server;
    private ClientCredentials credentials;
    private final AtomicLong nanos = new AtomicLong();
    private final List<String> forms = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile String body = "{\"access_token\":\"t1\",\"expires_in\":300}";

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/token", this::handle);
        server.start();
        credentials = newCredentials("http://localhost:" + server.getAddress().getPort() + "/token");
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        forms.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private ClientCredentials newCredentials(String tokenUri) {
        ClientCredentials.Settings settings =
                new ClientCredentials.Settings(tokenUri, "catalog-svc", "s3cr&t", Duration.ofSeconds(2));
        CircuitBreaker breaker = new CircuitBreaker(3, Duration.ofSeconds(10), nanos::get);
        return new ClientCredentials(settings, JsonMapper.builder().build(), breaker, nanos::get);
    }

    @Test
    void asksForTheTokenOfItsOwnClientAndEncodesTheForm() {
        String token = credentials.token();

        assertThat(token).isEqualTo("t1");
        String form = forms.get(0);
        assertThat(form).contains("grant_type=client_credentials");
        assertThat(form).contains("client_id=catalog-svc");
        assertThat(form).contains("client_secret=s3cr%26t");
    }

    @Test
    void keepsTheTokenUntilShortlyBeforeItExpires() {
        credentials.token();
        nanos.addAndGet(200 * SECOND);
        credentials.token();
        assertThat(forms).hasSize(1);

        nanos.addAndGet(80 * SECOND);
        credentials.token();
        assertThat(forms).hasSize(2);
    }

    @Test
    void invalidateMakesTheNextCallFetchANewToken() {
        credentials.token();
        credentials.invalidate();
        credentials.token();

        assertThat(forms).hasSize(2);
    }

    @Test
    void aRefusalIsAnUnavailableKeycloakAndNeverContainsTheSecret() {
        status = 401;
        body = "{\"error\":\"unauthorized_client\"}";

        Throwable failure = catchThrowable(() -> credentials.token());

        assertThat(failure).isInstanceOf(AppException.class);
        assertThat(((AppException) failure).status()).isEqualTo(503);
        assertThat(String.valueOf(failure.getMessage())).doesNotContain("s3cr");
    }

    @Test
    void anAnswerWithoutATokenIsAnUnavailableKeycloak() {
        body = "{\"expires_in\":300}";

        Throwable failure = catchThrowable(() -> credentials.token());

        assertThat(((AppException) failure).status()).isEqualTo(503);
    }

    @Test
    void aKeycloakThatCannotBeReachedIsAnUnavailableKeycloak() {
        ClientCredentials unreachable = newCredentials("http://localhost:1/token");

        Throwable failure = catchThrowable(unreachable::token);

        assertThat(((AppException) failure).status()).isEqualTo(503);
    }

    @Test
    void theBreakerOpensAfterTheThresholdAndStopsTheCalls() {
        status = 500;
        for (int i = 0; i < 3; i++) {
            var _ = catchThrowable(() -> credentials.token());
        }

        Throwable refused = catchThrowable(() -> credentials.token());

        assertThat(((AppException) refused).status()).isEqualTo(503);
        assertThat(forms).hasSize(3);
    }
}
