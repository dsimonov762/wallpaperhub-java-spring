package dev.wallpaperhub.notification.stream;

import dev.wallpaperhub.notification.inbox.InboxService;
import dev.wallpaperhub.notification.inbox.NotificationResponse;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.Problems;
import java.io.IOException;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The open Server-Sent Events connections of this instance (README 4.4, notification.yaml). A connection
 * <ol>
 *   <li>takes a place in {@code conn:{user}} (at most {@code maxConnections} over all instances, else {@code 429
 *       stream.too-many-connections}),
 *   <li>subscribes to {@code inbox:live:{user}}, so nothing that happens during the next step is lost,
 *   <li>replays what the client missed after {@code Last-Event-ID} (live frames wait until the replay is through, and an entry that
 *       was sent is not sent twice),
 *   <li>gets every new entry as {@code event: notification} with the entry id as the SSE {@code id}, and every 15 seconds a {@code
 *       heartbeat} (without id), which also renews the lease.
 * </ol>
 *
 * When Redis does not answer during a heartbeat the client gets an {@code error} event (a problem+json) and the stream is closed; it
 * reconnects with {@code Last-Event-ID} and replays what it missed. Entry ids are not compared with each other (the same millisecond has no order), they are only remembered.
 */
public class NotificationStreams {

    private static final Logger LOG = LoggerFactory.getLogger(NotificationStreams.class);

    /** How many ids a connection remembers having sent, to skip a replayed entry whose live frame comes late. */
    private static final int REMEMBERED = 500;

    private final StreamProperties properties;
    private final ConnectionLeases leases;
    private final LiveChannel live;
    private final InboxService inbox;
    private final JsonMapper mapper;
    private final Messages messages;
    private final Clock clock;
    private final ScheduledExecutorService scheduler;
    private final ConnectionGauge gauge;
    private final Map<String, Connection> open = new ConcurrentHashMap<>();

    public NotificationStreams(
            StreamProperties properties,
            ConnectionLeases leases,
            LiveChannel live,
            InboxService inbox,
            JsonMapper mapper,
            Messages messages,
            Clock clock,
            ScheduledExecutorService scheduler,
            ConnectionGauge gauge) {
        this.gauge = gauge;
        this.properties = properties;
        this.leases = leases;
        this.live = live;
        this.inbox = inbox;
        this.mapper = mapper;
        this.messages = messages;
        this.clock = clock;
        this.scheduler = scheduler;
    }

    /** How many connections this instance holds right now. */
    public int openConnections() {
        return open.size();
    }

    /**
     * Opens a stream for the user.
     *
     * @param lastEventId the {@code Last-Event-ID} of the client, or {@code null}
     * @param instance the request path, for the {@code instance} of a problem in an {@code error} event
     * @throws AppException {@code 429 stream.too-many-connections}, or {@code 503} when Redis does not answer
     */
    public SseEmitter open(String userId, String lastEventId, String instance) {
        String id = UUID.randomUUID().toString();
        long lease = properties.leaseTtl().toMillis();
        if (!leases.acquire(userId, id, properties.maxConnections(), clock.millis(), lease)) {
            throw new AppException(
                    429, "rate-limited", "stream.too-many-connections", Map.of("max", properties.maxConnections()));
        }
        Connection connection = new Connection(id, userId, instance);
        try {
            connection.start(lastEventId);
        } catch (RuntimeException e) {
            connection.close();
            throw e;
        }
        return connection.emitter;
    }

    /** The application stops: ends every connection and the scheduler of the heartbeats. */
    public void close() {
        closeAll();
        scheduler.shutdownNow();
    }

    /** Ends every connection of this instance; the clients reconnect to another instance. */
    public void closeAll() {
        for (Connection connection : List.copyOf(open.values())) {
            connection.emitter.complete();
            connection.close();
        }
    }

    /** One open stream. The flags and {@code sent} are guarded by {@code this}. */
    private final class Connection {

        private final String id;
        private final String userId;
        private final String instance;
        private final SseEmitter emitter = new SseEmitter(0L);
        private final List<String> pending = new ArrayList<>();
        private boolean replaying = true;
        private boolean closed;
        private final Set<String> sent = Collections.newSetFromMap(new LinkedHashMap<>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                return size() > REMEMBERED;
            }
        });
        private LiveChannel.Subscription subscription;
        private ScheduledFuture<?> heartbeat;

        Connection(String id, String userId, String instance) {
            this.id = id;
            this.userId = userId;
            this.instance = instance;
        }

        void start(String lastEventId) {
            emitter.onCompletion(this::close);
            emitter.onTimeout(emitter::complete);
            emitter.onError(e -> close());
            open.put(id, this);
            gauge.opened();
            subscription = live.subscribe(userId, this::onFrame);
            greet();
            if (lastEventId != null) {
                for (NotificationResponse missed : inbox.since(userId, lastEventId, properties.replayLimit())) {
                    synchronized (this) {
                        sendNotification(missed.id(), mapper.writeValueAsString(missed));
                    }
                }
            }
            synchronized (this) {
                replaying = false;
                for (String frame : pending) {
                    deliver(frame);
                }
                pending.clear();
            }
            long period = properties.heartbeat().toMillis();
            heartbeat = scheduler.scheduleAtFixedRate(this::beat, period, period, TimeUnit.MILLISECONDS);
        }

        /** A comment: the response starts with the first write, and a client waits for it to see the stream open. */
        private void greet() {
            synchronized (this) {
                try {
                    emitter.send(SseEmitter.event().comment("connected"));
                } catch (IOException | IllegalStateException e) {
                    close();
                }
            }
        }

        /** A frame of {@code inbox:live:{user}}, on a thread of the listener container. */
        synchronized void onFrame(String frame) {
            if (closed) {
                return;
            }
            if (replaying) {
                pending.add(frame);
            } else {
                deliver(frame);
            }
        }

        private void deliver(String frame) {
            try {
                JsonNode node = mapper.readTree(frame);
                JsonNode idNode = node.get("id");
                String entryId = idNode == null || idNode.isNull() ? null : idNode.asString();
                JsonNode data = node.get("data");
                if (entryId == null || data == null) {
                    return;
                }
                sendNotification(entryId, mapper.writeValueAsString(data));
            } catch (RuntimeException e) {
                LOG.warn(
                        "a frame of inbox:live:{} could not be forwarded: {}",
                        userId,
                        e.getClass().getSimpleName());
            }
        }

        /**
         * Sends an entry unless it went out already: a replay and the live frames can overlap (the frame of an entry that the replay
         * read can arrive after it). Ids are not compared: two entries of the same millisecond have no order in their ids.
         */
        private void sendNotification(String entryId, String json) {
            if (closed || !sent.add(entryId)) {
                return;
            }
            send("notification", entryId, json);
        }

        private void send(String event, String eventId, String json) {
            try {
                SseEmitter.SseEventBuilder builder = SseEmitter.event();
                if (eventId != null) {
                    builder.id(eventId);
                }
                emitter.send(builder.name(event).data(json));
            } catch (IOException | IllegalStateException e) {
                // the client is gone, or the response was completed meanwhile
                close();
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
                    send("heartbeat", null, mapper.writeValueAsString(Map.of("time", time)));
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

        /** Redis does not answer: tell the client why and close, it will reconnect and replay. */
        private void fail() {
            synchronized (this) {
                if (closed) {
                    return;
                }
                send("error", null, mapper.writeValueAsString(problem()));
            }
            emitter.complete();
            close();
        }

        private Map<String, Object> problem() {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("type", Problems.TYPE_BASE + "upstream-unavailable");
            body.put("title", messages.text(Messages.FALLBACK, "problem.upstream-unavailable.title", Map.of()));
            body.put("status", 503);
            body.put(
                    "detail",
                    messages.text(Messages.FALLBACK, "error.upstream.unavailable", Map.of("service", "redis")));
            body.put("instance", instance);
            body.put("code", "upstream.unavailable");
            return body;
        }

        /** Gives everything back; safe to call twice. */
        void close() {
            synchronized (this) {
                if (closed) {
                    return;
                }
                closed = true;
            }
            if (open.remove(id) != null) {
                gauge.closed();
            }
            if (heartbeat != null) {
                heartbeat.cancel(false);
            }
            if (subscription != null) {
                subscription.close();
            }
            try {
                leases.release(userId, id);
            } catch (RuntimeException e) {
                // Redis is down: the lease runs out by itself
                LOG.warn(
                        "the place of connection {} was not given back: {}",
                        id,
                        e.getClass().getSimpleName());
            }
        }
    }
}
