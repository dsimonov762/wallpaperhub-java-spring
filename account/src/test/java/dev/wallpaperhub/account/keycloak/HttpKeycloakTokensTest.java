package dev.wallpaperhub.account.keycloak;

import static org.assertj.core.api.Assertions.assertThat;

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

/** The refresh and logout calls against a small local server that answers like the token endpoints of Keycloak. */
class HttpKeycloakTokensTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private HttpServer server;
    private HttpKeycloakTokens client;
    private final AtomicLong nanos = new AtomicLong();
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final List<String> forms = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile String body = tokenJson();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/realms", this::handle);
        server.start();
        client = newClient();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        calls.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
        forms.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        boolean empty = status == 204 || bytes.length == 0;
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, empty ? -1 : bytes.length);
        if (!empty) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
        exchange.close();
    }

    private HttpKeycloakTokens newClient() {
        String base = "http://localhost:" + server.getAddress().getPort();
        String tokenUri = base + "/realms/wh/protocol/openid-connect/token";
        Duration connect = Duration.ofSeconds(1);
        Duration request = Duration.ofSeconds(2);
        Duration open = Duration.ofSeconds(10);
        KeycloakProperties properties =
                new KeycloakProperties(base, "wh", tokenUri, "account-svc", "secret", connect, request, 3, open);
        CircuitBreaker breaker = new CircuitBreaker(3, open, nanos::get);
        return new HttpKeycloakTokens(properties, JSON, breaker);
    }

    private static String tokenJson() {
        String access = "\"access_token\":\"a1\",\"refresh_token\":\"r2\",\"token_type\":\"Bearer\"";
        String lifetimes = "\"expires_in\":300,\"refresh_expires_in\":1800";
        return "{" + access + "," + lifetimes + "}";
    }

    private static RuntimeException failure(Runnable call) {
        try {
            call.run();
        } catch (RuntimeException e) {
            return e;
        }
        throw new AssertionError("expected a failure");
    }

    @Test
    void refreshAsksTheTokenEndpointForTheClientOfTheTokenAndMapsTheAnswer() {
        TokenSet tokens = client.refresh("web-spa", "old.token.value");

        assertThat(tokens.accessToken()).isEqualTo("a1");
        assertThat(tokens.refreshToken()).isEqualTo("r2");
        assertThat(tokens.tokenType()).isEqualTo("Bearer");
        assertThat(tokens.expiresIn()).isEqualTo(300);
        assertThat(tokens.refreshExpiresIn()).isEqualTo(1800);
        assertThat(calls).containsExactly("POST /realms/wh/protocol/openid-connect/token");
        String form = forms.get(0);
        assertThat(form).contains("grant_type=refresh_token");
        assertThat(form).contains("client_id=web-spa");
        assertThat(form).contains("refresh_token=old.token.value");
        assertThat(form).doesNotContain("client_secret");
    }

    @Test
    void aTokenThatKeycloakRefusesIsRefusedAndTheBreakerStaysClosed() {
        status = 400;
        body = "{\"error\":\"invalid_grant\"}";

        for (int i = 0; i < 5; i++) {
            RuntimeException e = failure(() -> client.refresh("web-spa", "old"));
            assertThat(e).isInstanceOf(RefreshTokenRefusedException.class);
        }

        assertThat(calls).hasSize(5);
    }

    @Test
    void aServerErrorIsAnUnavailableKeycloakAndTheBreakerOpensAfterTheThreshold() {
        status = 500;
        for (int i = 0; i < 3; i++) {
            RuntimeException e = failure(() -> client.refresh("web-spa", "old"));
            assertThat(e).isInstanceOf(AppException.class);
        }

        RuntimeException refused = failure(() -> client.refresh("web-spa", "old"));

        assertThat(refused).isInstanceOf(AppException.class);
        assertThat(calls).hasSize(3);
    }

    @Test
    void anAnswerWithoutTokensIsAnUnavailableKeycloak() {
        body = "{\"access_token\":\"a1\"}";

        RuntimeException e = failure(() -> client.refresh("web-spa", "old"));

        assertThat(e).isInstanceOf(AppException.class);
    }

    @Test
    void logoutSendsTheClientAndTheTokenToTheLogoutEndpoint() {
        status = 204;

        client.logout("web-spa", "old.token.value");

        assertThat(calls).containsExactly("POST /realms/wh/protocol/openid-connect/logout");
        assertThat(forms.get(0)).isEqualTo("client_id=web-spa&refresh_token=old.token.value");
    }

    @Test
    void aLogoutThatKeycloakRefusesIsRefused() {
        status = 400;
        body = "{\"error\":\"invalid_grant\"}";

        RuntimeException e = failure(() -> client.logout("web-spa", "old"));

        assertThat(e).isInstanceOf(RefreshTokenRefusedException.class);
    }
}
