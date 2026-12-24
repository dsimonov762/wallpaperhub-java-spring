package dev.wallpaperhub.notification.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.problem.Problems;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.socket.WebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What happens before the upgrade: who the caller is, the place in {@code conn:{user}}, and the problem+json of a refusal. */
class SocketHandshakeTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    private FakeStreamParts.Tickets tickets;
    private FakeStreamParts.Leases leases;
    private ScheduledExecutorService scheduler;
    private NotificationSockets sockets;
    private SocketHandshake handshake;
    private MockHttpServletRequest http;
    private MockHttpServletResponse out;
    private final Map<String, Object> attributes = new HashMap<>();
    private final WebSocketHandler handler = mock(WebSocketHandler.class);

    @BeforeEach
    void setUp() {
        tickets = new FakeStreamParts.Tickets();
        leases = new FakeStreamParts.Leases();
        scheduler = Executors.newScheduledThreadPool(1);
        Messages messages = Messages.load(mapper);
        StreamProperties properties =
                new StreamProperties(Duration.ofSeconds(15), Duration.ofSeconds(45), Duration.ofSeconds(30), 3, 100);
        sockets = new NotificationSockets(
                properties,
                leases,
                new FakeStreamParts.Live(),
                mapper,
                messages,
                Fixtures.clock(),
                scheduler,
                ConnectionGauge.NONE);
        handshake = new SocketHandshake(tickets, sockets, new Problems(messages), mapper);
        http = new MockHttpServletRequest("GET", "/api/v1/notifications/ws");
        http.addHeader("Upgrade", "websocket");
        out = new MockHttpServletResponse();
    }

    @AfterEach
    void tearDown() {
        sockets.close();
    }

    private boolean before() throws IOException {
        return handshake.beforeHandshake(
                new ServletServerHttpRequest(http), new ServletServerHttpResponse(out), handler, attributes);
    }

    private void after(Exception failure) {
        handshake.afterHandshake(
                new ServletServerHttpRequest(http), new ServletServerHttpResponse(out), handler, failure);
    }

    private JsonNode problem() throws Exception {
        return mapper.readTree(out.getContentAsString());
    }

    @Test
    void aTicketOpensTheSocketOfItsUserAndTakesAPlace() throws Exception {
        http.setParameter("ticket", tickets.issue(Fixtures.ALICE));

        assertThat(before()).isTrue();

        assertThat(attributes).containsEntry(NotificationSockets.USER, Fixtures.ALICE);
        assertThat(attributes.get(NotificationSockets.CONNECTION)).isInstanceOf(String.class);
        assertThat(leases.held).hasSize(1);
        assertThat(tickets.issued).isEmpty();
    }

    @Test
    void anAccessTokenOpensTheSocketToo() throws Exception {
        http.setUserPrincipal(new UsernamePasswordAuthenticationToken(Fixtures.BOB, null, List.of()));

        assertThat(before()).isTrue();

        assertThat(attributes).containsEntry(NotificationSockets.USER, Fixtures.BOB);
    }

    @Test
    void neitherATokenNorATicketIsA401WithAProblemAndNoPlace() throws Exception {
        assertThat(before()).isFalse();

        assertThat(out.getStatus()).isEqualTo(401);
        assertThat(out.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
        assertThat(out.getContentType()).startsWith("application/problem+json");
        assertThat(problem().get("status").asInt()).isEqualTo(401);
        assertThat(problem().get("type").asString()).endsWith("/unauthorized");
        assertThat(leases.held).isEmpty();
    }

    @Test
    void aTicketThatIsNotKnownIsA401WithItsCode() throws Exception {
        http.setParameter("ticket", "nope");

        assertThat(before()).isFalse();

        assertThat(out.getStatus()).isEqualTo(401);
        assertThat(problem().get("code").asString()).isEqualTo("stream.ticket-invalid");
        assertThat(leases.held).isEmpty();
    }

    @Test
    void aFourthSocketIsA429WithAProblemAndItsCode() throws Exception {
        http.setParameter("ticket", tickets.issue(Fixtures.ALICE));
        leases.refuse = true;

        assertThat(before()).isFalse();

        assertThat(out.getStatus()).isEqualTo(429);
        assertThat(problem().get("code").asString()).isEqualTo("stream.too-many-connections");
        assertThat(problem().get("instance").asString()).isEqualTo("/api/v1/notifications/ws");
    }

    @Test
    void aRequestThatDoesNotAskForAnUpgradeIsLeftToSpringAndTakesNoPlace() throws Exception {
        MockHttpServletRequest plain = new MockHttpServletRequest("GET", "/api/v1/notifications/ws");
        plain.setParameter("ticket", tickets.issue(Fixtures.ALICE));

        boolean go = handshake.beforeHandshake(
                new ServletServerHttpRequest(plain), new ServletServerHttpResponse(out), handler, attributes);

        assertThat(go).isTrue();
        assertThat(leases.held).isEmpty();
        assertThat(attributes).isEmpty();
        assertThat(tickets.issued).hasSize(1);
    }

    @Test
    void aHandshakeThatFailsLaterGivesThePlaceBack() throws Exception {
        http.setParameter("ticket", tickets.issue(Fixtures.ALICE));
        before();
        assertThat(leases.held).hasSize(1);

        after(new IllegalStateException("bad Sec-WebSocket-Key"));

        assertThat(leases.held).isEmpty();
    }

    @Test
    void aHandshakeThatDidNotSwitchProtocolsGivesThePlaceBack() throws Exception {
        http.setParameter("ticket", tickets.issue(Fixtures.ALICE));
        before();
        out.setStatus(400);

        after(null);

        assertThat(leases.held).isEmpty();
    }

    @Test
    void aHandshakeThatSwitchedProtocolsKeepsThePlaceForTheSocket() throws Exception {
        http.setParameter("ticket", tickets.issue(Fixtures.ALICE));
        before();
        out.setStatus(101);

        after(null);

        assertThat(leases.held).hasSize(1);
    }
}
