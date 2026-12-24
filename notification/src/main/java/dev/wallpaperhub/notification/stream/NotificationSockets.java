package dev.wallpaperhub.notification.stream;

import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.Problems;
import java.io.IOException;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.json.JsonMapper;

/**
 * The WebSocket flavor of the push channel (notification.yaml, {@code /notifications/ws}): the same events as the SSE stream as JSON
 * text frames {@code {event, id, data}} (the live frames of {@code inbox:live:{user}} already are that, so they are forwarded as
 * they are), a {@code heartbeat} frame every 15 seconds that renews the lease in {@code conn:{user}}, and an {@code error} frame
 * before the close when Redis stops answering. There is no replay: a client that reconnects catches up with {@code GET
 * /notifications}.
 *
 * <p>The handshake ({@link SocketHandshake}) decides who the caller is and takes the place in {@code conn:{user}} (so that a
 * refusal is a {@code 401} or {@code 429} response, not a closed socket); this handler subscribes the connection and keeps the place
 * until it is closed. What the client sends is ignored.
 */
public class NotificationSockets extends TextWebSocketHandler {

    /** Attribute of the session: the user id that the handshake found. */
    static final String USER = "stream.user";

    /** Attribute of the session: the id of the connection, the member of {@code conn:{user}}. */
    static final String CONNECTION = "stream.connection";

    private static final Logger LOG = LoggerFactory.getLogger(NotificationSockets.class);
    private static final int SEND_TIME_LIMIT_MS = 10_000;
    private static final int SEND_BUFFER_LIMIT = 64 * 1024;
    private static final int RECEIVE_LIMIT = 1024;

    private final StreamProperties properties;
    private final ConnectionLeases leases;
    private final LiveChannel live;
    private final JsonMapper mapper;
    private final Messages messages;
    private final Clock clock;
    private final ScheduledExecutorService scheduler;
    private final ConnectionGauge gauge;
    private final Map<String, Connection> open = new ConcurrentHashMap<>();

    public NotificationSockets(
            StreamProperties properties,
            ConnectionLeases leases,
            LiveChannel live,
            JsonMapper mapper,
            Messages messages,
            Clock clock,
            ScheduledExecutorService scheduler,
            ConnectionGauge gauge) {
        this.gauge = gauge;
        this.properties = properties;
        this.leases = leases;
        this.live = live;
        this.mapper = mapper;
        this.messages = messages;
        this.clock = clock;
        this.scheduler = scheduler;
    }

    /** How many sockets this instance holds right now. */
    public int openConnections() {
        return open.size();
    }

    /**
     * Takes a place in {@code conn:{user}} for a socket that is about to open.
     *
     * @return the id of the connection
     * @throws AppException {@code 429 stream.too-many-connections}
     */
    String reserve(String userId) {
        String id = UUID.randomUUID().toString();
        long lease = properties.leaseTtl().toMillis();
        if (!leases.acquire(userId, id, properties.maxConnections(), clock.millis(), lease)) {
            throw new AppException(
                    429, "rate-limited", "stream.too-many-connections", Map.of("max", properties.maxConnections()));
        }
        return id;
    }

    /** Gives a place back that no socket took (the handshake failed after {@link #reserve}). */
    void release(String userId, String connectionId) {
        try {
            leases.release(userId, connectionId);
        } catch (RuntimeException e) {
            // Redis is down: the lease runs out by itself
            String why = e.getClass().getSimpleName();
            LOG.warn("the place of connection {} was not given back: {}", connectionId, why);
        }
    }

    /** The application stops: closes every socket and the scheduler of the heartbeats. */
    public void close() {
        closeAll();
        scheduler.shutdownNow();
    }

    /** Closes every socket of this instance with 1001 (going away); the clients reconnect to another instance. */
    public void closeAll() {
        for (Connection connection : List.copyOf(open.values())) {
            connection.close(CloseStatus.GOING_AWAY);
        }
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Object user = session.getAttributes().get(USER);
        Object id = session.getAttributes().get(CONNECTION);
        if (!(user instanceof String userId) || !(id instanceof String connectionId)) {
            closeQuietly(session, CloseStatus.POLICY_VIOLATION);
            return;
        }
        session.setTextMessageSizeLimit(RECEIVE_LIMIT);
        var safe = new ConcurrentWebSocketSessionDecorator(session, SEND_TIME_LIMIT_MS, SEND_BUFFER_LIMIT);
        Connection connection = new Connection(connectionId, userId, session.getId(), safe);
        open.put(session.getId(), connection);
        gauge.opened();
        try {
            connection.start();
        } catch (RuntimeException e) {
            String why = e.getClass().getSimpleName();
            LOG.warn("socket {} could not be started: {}", connectionId, why);
            connection.close(CloseStatus.SERVER_ERROR);
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        // the channel is one way: what a client sends is ignored (pings are answered by the container)
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        String why = exception.getClass().getSimpleName();
        LOG.debug("socket {}: transport error {}", session.getId(), why);
        Connection connection = open.get(session.getId());
        if (connection != null) {
            connection.close(null);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Connection connection = open.get(session.getId());
        if (connection != null) {
            connection.close(null);
        }
    }

    private static void closeQuietly(WebSocketSession session, CloseStatus status) {
        try {
            session.close(status);
        } catch (IOException e) {
            LOG.debug("socket {} was closed already", session.getId());
        }
    }

    /** One open socket. {@code closed} is guarded by {@code this}. */
    private final class Connection {

        private final String id;
        private final String userId;
        private final String sessionId;
        private final WebSocketSession session;
        private boolean closed;
        private LiveChannel.Subscription subscription;
        private ScheduledFuture<?> heartbeat;

        Connection(String id, String userId, String sessionId, WebSocketSession session) {
            this.id = id;
            this.userId = userId;
            this.sessionId = sessionId;
            this.session = session;
        }

        void start() {
            subscription = live.subscribe(userId, this::onFrame);
            long period = properties.heartbeat().toMillis();
            heartbeat = scheduler.scheduleAtFixedRate(this::beat, period, period, TimeUnit.MILLISECONDS);
        }

        /** A frame of {@code inbox:live:{user}}: already a {@code WebSocketFrame}, on a thread of the listener container. */
        synchronized void onFrame(String frame) {
            if (!closed) {
                send(frame);
            }
        }

        private void send(String json) {
            try {
                session.sendMessage(new TextMessage(json));
            } catch (IOException | RuntimeException e) {
                // the client is gone, or too slow (the decorator closes the session when its buffer is full)
                close(CloseStatus.SERVER_ERROR);
            }
        }

        private void beat() {
            try {
                synchronized (this) {
                    if (closed) {
                        return;
                    }
                    String time =
                            clock.instant().truncatedTo(ChronoUnit.SECONDS).toString();
                    send(frame("heartbeat", Map.of("time", time)));
                    if (closed) {
                        // the write failed and close() gave the place back: renewing would take it again
                        return;
                    }
                    leases.renew(
                            userId, id, clock.millis(), properties.leaseTtl().toMillis());
                }
            } catch (RuntimeException e) {
                fail();
            }
        }

        /** Redis does not answer: tell the client why and close, it will reconnect. */
        private void fail() {
            synchronized (this) {
                if (closed) {
                    return;
                }
                send(frame("error", problem()));
            }
            close(CloseStatus.SERVER_ERROR);
        }

        private String frame(String event, Object data) {
            Map<String, Object> frame = new LinkedHashMap<>();
            frame.put("event", event);
            frame.put("id", null);
            frame.put("data", data);
            return mapper.writeValueAsString(frame);
        }

        private Map<String, Object> problem() {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("type", Problems.TYPE_BASE + "upstream-unavailable");
            body.put("title", messages.text(Messages.FALLBACK, "problem.upstream-unavailable.title", Map.of()));
            body.put("status", 503);
            body.put(
                    "detail",
                    messages.text(Messages.FALLBACK, "error.upstream.unavailable", Map.of("service", "redis")));
            body.put("instance", SocketHandshake.PATH);
            body.put("code", "upstream.unavailable");
            return body;
        }

        /** Gives everything back; safe to call twice. {@code status} is how the socket is closed, or {@code null} if it is closed. */
        void close(CloseStatus status) {
            synchronized (this) {
                if (closed) {
                    return;
                }
                closed = true;
            }
            if (open.remove(sessionId) != null) {
                gauge.closed();
            }
            if (heartbeat != null) {
                heartbeat.cancel(false);
            }
            if (subscription != null) {
                subscription.close();
            }
            release(userId, id);
            if (status != null) {
                closeQuietly(session, status);
            }
        }
    }
}
