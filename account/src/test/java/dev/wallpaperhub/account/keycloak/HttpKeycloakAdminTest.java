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
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The Keycloak admin client against a small local server that answers like Keycloak. */
class HttpKeycloakAdminTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID NEW_ID = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final String SECRET = "very-secret-value";
    private static final String PASSWORD = "Correct-horse-1";
    private static final NewKeycloakUser USER =
            new NewKeycloakUser("carol", "carol@example.test", PASSWORD, "Carol C.", "de");

    private HttpServer server;
    private HttpKeycloakAdmin admin;
    private final AtomicLong nanos = new AtomicLong();
    private final AtomicInteger tokens = new AtomicInteger();
    private final List<String> tokenForms = new CopyOnWriteArrayList<>();
    private final List<String> adminCalls = new CopyOnWriteArrayList<>();
    private final List<String> adminAuthorization = new CopyOnWriteArrayList<>();
    private final List<String> adminBodies = new CopyOnWriteArrayList<>();
    private final Deque<Integer> adminStatuses = new ConcurrentLinkedDeque<>();
    private volatile int tokenStatus = 200;
    private volatile int tokenSeconds = 300;
    private volatile String errorBody = "{}";
    private volatile boolean stopped;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/token", this::tokenHandler);
        server.createContext("/admin", this::adminHandler);
        server.start();
        admin = client();
    }

    @AfterEach
    void stopServer() {
        if (!stopped) {
            server.stop(0);
        }
    }

    private void tokenHandler(HttpExchange exchange) throws IOException {
        tokenForms.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String body = """
                {"access_token":"token-%d","expires_in":%d}""".formatted(tokens.incrementAndGet(), tokenSeconds);
        respond(exchange, tokenStatus, body, null);
    }

    private void adminHandler(HttpExchange exchange) throws IOException {
        adminCalls.add(
                exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
        adminAuthorization.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
        adminBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        Integer next = adminStatuses.poll();
        int status = next == null ? 201 : next;
        String location = "http://localhost/admin/realms/wh/users/" + NEW_ID;
        if (status == 201) {
            respond(exchange, status, "", location);
        } else if (status == 204) {
            respond(exchange, status, "", null);
        } else {
            respond(exchange, status, errorBody, null);
        }
    }

    private static void respond(HttpExchange exchange, int status, String body, String location) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        if (location != null) {
            exchange.getResponseHeaders().add("Location", location);
        }
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
        exchange.close();
    }

    private KeycloakProperties properties() {
        String base = "http://localhost:" + server.getAddress().getPort();
        Duration connect = Duration.ofSeconds(1);
        Duration request = Duration.ofSeconds(2);
        Duration open = Duration.ofSeconds(10);
        return new KeycloakProperties(base, "wh", base + "/token", "account-svc", SECRET, connect, request, 3, open);
    }

    private HttpKeycloakAdmin client() {
        CircuitBreaker breaker = new CircuitBreaker(3, Duration.ofSeconds(10), nanos::get);
        return new HttpKeycloakAdmin(properties(), JSON, breaker, nanos::get);
    }

    private AppException unavailable(Runnable call) {
        try {
            call.run();
        } catch (AppException e) {
            return e;
        }
        throw new AssertionError("expected an AppException");
    }

    private KeycloakRefusedException.Reason refusal(Runnable call) {
        try {
            call.run();
        } catch (KeycloakRefusedException e) {
            return e.reason();
        }
        throw new AssertionError("expected a KeycloakRefusedException");
    }

    @Test
    void createsTheUserWithTheTokenOfTheServiceAndReturnsTheIdOfTheLocationHeader() {
        assertThat(admin.createUser(USER)).isEqualTo(NEW_ID);

        assertThat(adminCalls).containsExactly("POST /admin/realms/wh/users");
        assertThat(adminAuthorization).containsExactly("Bearer token-1");
        String form = tokenForms.get(0);
        assertThat(form).contains("grant_type=client_credentials");
        assertThat(form).contains("client_id=account-svc");
        assertThat(form).contains("client_secret=" + SECRET);
        JsonNode body = JSON.readTree(adminBodies.get(0));
        String locale = body.get("attributes").get("locale").get(0).asString();
        JsonNode credential = body.get("credentials").get(0);
        assertThat(body.get("username").asString()).isEqualTo("carol");
        assertThat(body.get("email").asString()).isEqualTo("carol@example.test");
        assertThat(body.get("enabled").asBoolean()).isTrue();
        assertThat(locale).isEqualTo("de");
        assertThat(credential.get("value").asString()).isEqualTo(PASSWORD);
        assertThat(credential.get("temporary").asBoolean()).isFalse();
    }

    @Test
    void theTokenIsCachedUntilShortlyBeforeItExpires() {
        admin.createUser(USER);
        admin.createUser(USER);
        assertThat(tokens.get()).isEqualTo(1);

        nanos.addAndGet(Duration.ofSeconds(280).toNanos()); // 300 s token, 30 s of safety: 270 s are usable
        admin.createUser(USER);

        assertThat(tokens.get()).isEqualTo(2);
        assertThat(adminAuthorization).containsExactly("Bearer token-1", "Bearer token-1", "Bearer token-2");
    }

    @Test
    void aRefusedTokenIsTriedAgainOnceWithANewOne() {
        adminStatuses.add(401);

        assertThat(admin.createUser(USER)).isEqualTo(NEW_ID);

        assertThat(adminAuthorization).containsExactly("Bearer token-1", "Bearer token-2");
    }

    @Test
    void aNameThatIsTakenAndAnAddressThatIsTakenAreTold() {
        adminStatuses.add(409);
        errorBody = "{\"errorMessage\":\"User exists with same username\"}";
        KeycloakRefusedException.Reason name = refusal(() -> admin.createUser(USER));
        assertThat(name).isEqualTo(KeycloakRefusedException.Reason.USERNAME_TAKEN);

        adminStatuses.add(409);
        errorBody = "{\"errorMessage\":\"User exists with same email\"}";
        KeycloakRefusedException.Reason email = refusal(() -> admin.createUser(USER));
        assertThat(email).isEqualTo(KeycloakRefusedException.Reason.EMAIL_TAKEN);
    }

    @Test
    void aPasswordThatTheRealmRefusesIsTold() {
        adminStatuses.add(400);
        errorBody = "{\"errorMessage\":\"Password policy not met\"}";
        KeycloakRefusedException.Reason password = refusal(() -> admin.createUser(USER));
        assertThat(password).isEqualTo(KeycloakRefusedException.Reason.PASSWORD);

        adminStatuses.add(400);
        errorBody = "{\"errorMessage\":\"Something else\"}";
        KeycloakRefusedException.Reason other = refusal(() -> admin.createUser(USER));
        assertThat(other).isEqualTo(KeycloakRefusedException.Reason.INVALID);
    }

    @Test
    void aServerErrorIsAnUnavailableKeycloakAndTheBreakerOpensAfterTheThreshold() {
        for (int i = 0; i < 3; i++) {
            adminStatuses.add(500);
            AppException failed = unavailable(() -> admin.createUser(USER));
            assertThat(failed.status()).isEqualTo(503);
        }
        int calls = adminCalls.size();

        AppException refused = unavailable(() -> admin.createUser(USER));

        assertThat(refused.status()).isEqualTo(503);
        assertThat(refused.code()).isEqualTo("upstream.unavailable");
        assertThat(adminCalls).hasSize(calls); // refused at once, Keycloak was not asked
    }

    @Test
    void aTokenEndpointThatRefusesTheCredentialsIsAnUnavailableKeycloakAndNoAdminCallIsMade() {
        tokenStatus = 401;

        AppException e = unavailable(() -> admin.createUser(USER));

        String message = String.valueOf(e.getMessage());
        assertThat(e.status()).isEqualTo(503);
        assertThat(adminCalls).isEmpty();
        assertThat(message).doesNotContain(SECRET);
    }

    @Test
    void aTrialCallThatFailsAtTheTokenDoesNotLeaveTheBreakerStuck() {
        admin.createUser(USER); // a token is cached
        for (int i = 0; i < 3; i++) {
            adminStatuses.add(500);
            unavailable(() -> admin.createUser(USER));
        }
        nanos.addAndGet(Duration.ofMinutes(5).toNanos()); // the breaker is half open and the token is too old
        tokenStatus = 401;
        unavailable(() -> admin.createUser(USER)); // the trial call fails before it reaches the admin API
        assertThat(tokens.get()).isEqualTo(2);

        nanos.addAndGet(Duration.ofSeconds(11).toNanos());
        tokenStatus = 200;

        assertThat(admin.createUser(USER)).isEqualTo(NEW_ID);
    }

    @Test
    void aKeycloakThatIsNotThereIsAnUnavailableKeycloak() {
        server.stop(0);
        stopped = true;

        AppException e = unavailable(() -> admin.createUser(USER));

        assertThat(e.status()).isEqualTo(503);
    }

    @Test
    void deleteRemovesTheUserAndAnUnknownUserIsNotAnError() {
        adminStatuses.add(204);
        admin.deleteUser(NEW_ID);
        adminStatuses.add(404);
        admin.deleteUser(NEW_ID);

        String delete = "DELETE /admin/realms/wh/users/" + NEW_ID;
        assertThat(adminCalls).containsExactly(delete, delete);
    }

    @Test
    void disableReadsTheUserAndPutsItBackWithEnabledFalse() {
        adminStatuses.add(200);
        adminStatuses.add(204);
        errorBody = "{\"id\":\"x\",\"username\":\"carol\",\"enabled\":true,\"attributes\":{\"locale\":[\"de\"]}}";

        admin.disableUser(NEW_ID);

        String url = "/admin/realms/wh/users/" + NEW_ID;
        assertThat(adminCalls).containsExactly("GET " + url, "PUT " + url);
        JsonNode sent = JSON.readTree(adminBodies.get(1));
        String locale = sent.get("attributes").get("locale").get(0).asString();
        assertThat(sent.get("enabled").asBoolean()).isFalse();
        assertThat(sent.get("username").asString()).isEqualTo("carol");
        assertThat(locale).isEqualTo("de");
    }

    @Test
    void disablingAnUnknownUserIsNotAnError() {
        adminStatuses.add(404);

        admin.disableUser(NEW_ID);

        assertThat(adminCalls).hasSize(1);
    }

    @Test
    void aFailedLookupOrUpdateWhileDisablingIsAnUnavailableKeycloak() {
        adminStatuses.add(500);
        AppException lookup = unavailable(() -> admin.disableUser(NEW_ID));
        assertThat(lookup.status()).isEqualTo(503);

        adminStatuses.add(200);
        adminStatuses.add(500);
        errorBody = "{\"username\":\"carol\"}";
        AppException update = unavailable(() -> admin.disableUser(NEW_ID));
        assertThat(update.status()).isEqualTo(503);
    }

    @Test
    void aFailedDeleteIsAnUnavailableKeycloak() {
        adminStatuses.add(500);

        AppException e = unavailable(() -> admin.deleteUser(NEW_ID));

        assertThat(e.status()).isEqualTo(503);
    }

    @Test
    void neitherTheSecretNorThePasswordShowsInATextForm() {
        String properties = properties().toString();
        String user = USER.toString();
        assertThat(properties).doesNotContain(SECRET);
        assertThat(user).doesNotContain(PASSWORD);
    }
}
