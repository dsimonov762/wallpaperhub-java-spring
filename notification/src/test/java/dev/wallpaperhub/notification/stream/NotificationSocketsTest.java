package dev.wallpaperhub.notification.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.problem.AppException;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The WebSocket handler with the Redis parts replaced by fakes and the session by a mock that records what is sent. */
class NotificationSocketsTest {

    private static final String FRAME =
            "{\"event\":\"notification\",\"id\":\"ntf_1\",\"data\":{\"id\":\"ntf_1\",\"title\":\"Hello\"}}";

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final CountingGauge gauge = new CountingGauge();

    private FakeStreamParts.Leases leases;
    private FakeStreamParts.Live live;
    private ScheduledExecutorService scheduler;
    private NotificationSockets sockets;
    private WebSocketSession session;
    private final List<String> sent = new CopyOnWriteArrayList<>();
    private final Map<String, Object> attributes = new HashMap<>();

    @BeforeEach
    void setUp() throws IOException {
        session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn("session-1");
        when(session.isOpen()).thenReturn(true);
        when(session.getAttributes()).thenReturn(attributes);
        doAnswer(call -> {
                    TextMessage message = call.getArgument(0);
                    sent.add(message.getPayload());
                    return null;
                })
                .when(session)
                .sendMessage(any());
        build(Duration.ofSeconds(15));
    }

    @AfterEach
    void tearDown() {
        sockets.close();
    }

    private void build(Duration heartbeat) {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        leases = new FakeStreamParts.Leases();
        live = new FakeStreamParts.Live();
        scheduler = Executors.newScheduledThreadPool(1);
        StreamProperties properties =
                new StreamProperties(heartbeat, Duration.ofSeconds(45), Duration.ofSeconds(30), 3, 100);
        sockets = new NotificationSockets(
                properties,
                leases,
                live,
                mapper,
                Messages.load(mapper),
                Fixtures.clock(),
                scheduler,
                gauge);
    }

    private void connect(String userId) {
        attributes.put(NotificationSockets.USER, userId);
        attributes.put(NotificationSockets.CONNECTION, sockets.reserve(userId));
        sockets.afterConnectionEstablished(session);
    }

    @Test
    void aLiveFrameIsForwardedAsItIs() {
        connect(Fixtures.ALICE);

        live.publish(Fixtures.ALICE, FRAME);

        assertThat(sent).containsExactly(FRAME);
        assertThat(sockets.openConnections()).isEqualTo(1);
    }

    @Test
    void whatIsMeantForAnotherUserDoesNotArrive() {
        connect(Fixtures.ALICE);

        live.publish(Fixtures.BOB, FRAME);

        assertThat(sent).isEmpty();
    }

    @Test
    void aHeartbeatFrameWithTheTimeAndNoIdComesEveryPeriodAndRenewsTheLease() throws Exception {
        build(Duration.ofMillis(40));
        connect(Fixtures.ALICE);

        Eventually.until("a heartbeat", () -> leases.renewed.get() > 0 && !sent.isEmpty());

        JsonNode frame = mapper.readTree(sent.get(0));
        assertThat(frame.get("event").asString()).isEqualTo("heartbeat");
        assertThat(frame.get("id").isNull()).isTrue();
        assertThat(frame.get("data").get("time").asString()).isEqualTo("2026-12-01T10:00:00Z");
    }

    @Test
    void aRedisThatStopsAnsweringEndsTheSocketWithAnErrorFrameAndCode1011() throws Exception {
        build(Duration.ofMillis(40));
        connect(Fixtures.ALICE);

        leases.down.set(true);

        Eventually.until("the close", () -> sockets.openConnections() == 0);
        JsonNode error = null;
        for (String text : sent) {
            JsonNode frame = mapper.readTree(text);
            if ("error".equals(frame.get("event").asString())) {
                error = frame;
            }
        }
        assertThat(error).isNotNull();
        assertThat(error.get("data").get("status").asInt()).isEqualTo(503);
        assertThat(error.get("data").get("code").asString()).isEqualTo("upstream.unavailable");
        verify(session).close(CloseStatus.SERVER_ERROR);
        assertThat(live.subscribers(Fixtures.ALICE)).isZero();
        assertThat(leases.held).isEmpty();
    }

    @Test
    void aClientThatClosesGivesTheLeaseAndTheSubscriptionBack() {
        connect(Fixtures.ALICE);
        assertThat(leases.held).hasSize(1);

        sockets.afterConnectionClosed(session, CloseStatus.NORMAL);

        assertThat(leases.held).isEmpty();
        assertThat(live.subscribers(Fixtures.ALICE)).isZero();
        assertThat(sockets.openConnections()).isZero();
    }

    @Test
    void theGaugeCountsEveryConnectionOnceWhenItOpensAndOnceWhenItEnds() {
        connect(Fixtures.ALICE);
        assertThat(gauge.open()).isEqualTo(1);

        sockets.afterConnectionClosed(session, CloseStatus.NORMAL);
        // a second report of the same end (a close after an error) must not count twice
        sockets.afterConnectionClosed(session, CloseStatus.NORMAL);

        assertThat(gauge.opened).hasValue(1);
        assertThat(gauge.closed).hasValue(1);
    }

    @Test
    void theGaugeCountsAConnectionThatClosingAllEnds() {
        connect(Fixtures.ALICE);

        sockets.closeAll();

        assertThat(gauge.open()).isZero();
        assertThat(gauge.closed).hasValue(1);
    }

    @Test
    void aSessionThatIsRefusedAtOnceIsNotCounted() {
        sockets.afterConnectionEstablished(session);

        assertThat(gauge.opened).hasValue(0);
        assertThat(gauge.closed).hasValue(0);
    }

    @Test
    void aTransportErrorClosesTheConnectionToo() {
        connect(Fixtures.ALICE);

        sockets.handleTransportError(session, new IOException("broken pipe"));

        assertThat(leases.held).isEmpty();
        assertThat(sockets.openConnections()).isZero();
    }

    @Test
    void closingAllSocketsSaysGoingAway() throws IOException {
        connect(Fixtures.ALICE);

        sockets.closeAll();

        verify(session).close(CloseStatus.GOING_AWAY);
        assertThat(leases.held).isEmpty();
        assertThat(live.subscribers(Fixtures.ALICE)).isZero();
    }

    @Test
    void whatTheClientSendsIsIgnored() throws Exception {
        connect(Fixtures.ALICE);

        sockets.handleMessage(session, new TextMessage("hello"));

        assertThat(sent).isEmpty();
        assertThat(sockets.openConnections()).isEqualTo(1);
    }

    @Test
    void aWriteThatFailsClosesTheConnectionAndGivesTheLeaseBack() throws IOException {
        doThrow(new IOException("broken pipe")).when(session).sendMessage(any());
        connect(Fixtures.ALICE);

        live.publish(Fixtures.ALICE, FRAME);

        assertThat(sockets.openConnections()).isZero();
        assertThat(leases.held).isEmpty();
        assertThat(live.subscribers(Fixtures.ALICE)).isZero();
    }

    @Test
    void aSessionWithoutWhatTheHandshakeSetIsClosed() throws IOException {
        sockets.afterConnectionEstablished(session);

        verify(session).close(CloseStatus.POLICY_VIOLATION);
        assertThat(sockets.openConnections()).isZero();
    }

    @Test
    void aFourthPlaceIsRefusedWithTooManyConnections() {
        leases.refuse = true;

        AppException refused = null;
        try {
            sockets.reserve(Fixtures.ALICE);
        } catch (AppException e) {
            refused = e;
        }

        assertThat(refused).isNotNull();
        assertThat(refused.status()).isEqualTo(429);
        assertThat(refused.code()).isEqualTo("stream.too-many-connections");
    }
}
