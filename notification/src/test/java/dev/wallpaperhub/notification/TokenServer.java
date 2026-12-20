package dev.wallpaperhub.notification;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import dev.wallpaperhub.platform.security.ClientCredentials;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.json.JsonMapper;

/** The token endpoint of Keycloak, as much of it as the clients of this service need: every call gets the token {@code t1}. */
public final class TokenServer implements AutoCloseable {

    private final HttpServer server;
    private final AtomicInteger calls = new AtomicInteger();

    public TokenServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/token", this::handle);
        server.start();
    }

    private void handle(HttpExchange exchange) throws IOException {
        calls.incrementAndGet();
        exchange.getRequestBody().readAllBytes();
        byte[] bytes = "{\"access_token\":\"t1\",\"expires_in\":300}".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** How often a token was asked for. */
    public int calls() {
        return calls.get();
    }

    public ClientCredentials credentials() {
        String uri = "http://localhost:" + server.getAddress().getPort() + "/token";
        ClientCredentials.Settings settings =
                new ClientCredentials.Settings(uri, "notification-svc", "secret", Duration.ofSeconds(2));
        CircuitBreaker breaker = new CircuitBreaker(5, Duration.ofSeconds(10), System::nanoTime);
        return new ClientCredentials(settings, JsonMapper.builder().build(), breaker, System::nanoTime);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
