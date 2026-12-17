package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.kafka.AvroEvents;
import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.SchemaLookup;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.apache.kafka.common.KafkaException;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link WallpaperEvents} on Kafka ({@code catalog.wallpaper.published.v1} and {@code catalog.wallpaper.moderated.v1}), written the way README 5.6 says: Avro in the Confluent wire format with the schema of Schema
 * Registry (checked against it before the bytes leave), the wallpaper id as the key, and the headers {@code event-id},
 * {@code correlation-id} and {@code traceparent}.
 *
 * <p>There is no outbox and no retry queue: the event is published after the commit by the thread that published the wallpaper
 * (README 4.1: "publishes directly after commit, best effort"; {@code keys.yaml} has no {@code queue:catalog:*} either). If Kafka or
 * the registry does not answer within the send timeout, the log says so and the event is lost; the wallpaper stays {@code PUBLISHED}.
 * The work runs on a thread of its own, so that a slow Kafka does not slow down {@code POST /wallpapers}. The id of the event is made from the wallpaper id, so a wallpaper that is published once has one event id.
 */
class KafkaWallpaperEvents implements WallpaperEvents {

    static final String TOPIC = "catalog.wallpaper.published.v1";
    static final String MODERATED_TOPIC = "catalog.wallpaper.moderated.v1";

    private static final Logger LOG = LoggerFactory.getLogger(KafkaWallpaperEvents.class);

    private final SchemaLookup schemas;
    private final EventPublisher publisher;
    private final Duration sendTimeout;
    private final Executor executor;

    /** The {@code executor} runs the hand-over to Kafka: a thread of its own in the service, the calling thread in a test. */
    KafkaWallpaperEvents(SchemaLookup schemas, EventPublisher publisher, Duration sendTimeout, Executor executor) {
        this.schemas = schemas;
        this.publisher = publisher;
        this.sendTimeout = sendTimeout;
        this.executor = executor;
    }

    @Override
    public void published(Document wallpaper) {
        handOver("published", TOPIC, wallpaper, KafkaWallpaperEvents::payload);
    }

    @Override
    public void moderated(Document wallpaper) {
        handOver("moderation", MODERATED_TOPIC, wallpaper, KafkaWallpaperEvents::moderationPayload);
    }

    /** Hands the work to the executor with the trace context of the caller, so that a Kafka that is slow does not hold up the request. */
    private void handOver(
            String what, String topic, Document wallpaper, Function<Document, Map<String, Object>> payload) {
        try {
            executor.execute(Context.current().wrap(() -> deliver(what, topic, wallpaper, payload)));
        } catch (RejectedExecutionException e) {
            String id = wallpaper.getString("_id");
            LOG.error("the {} event of the wallpaper {} was not started and is lost", what, id, e);
        }
    }

    private void deliver(
            String what, String topic, Document wallpaper, Function<Document, Map<String, Object>> payload) {
        String id = wallpaper.getString("_id");
        try {
            send(topic, id, payload.apply(wallpaper));
            LOG.info("the {} event of the wallpaper {} was handed to Kafka", what, id);
        } catch (DeliveryException e) {
            String reason = e.getMessage();
            LOG.warn("the {} event of the wallpaper {} could not be published and is lost: {}", what, id, reason, e);
        } catch (RuntimeException e) {
            LOG.error("the {} event of the wallpaper {} cannot be built and is lost", what, id, e);
        }
    }

    /** The broker, the registry or the network did not do their part. Anything else (the payload does not fit the schema) is a bug. */
    static final class DeliveryException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        DeliveryException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    static Map<String, Object> payload(Document wallpaper) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", eventId(wallpaper.getString("_id")).toString());
        payload.put("wallpaperId", wallpaper.getString("_id"));
        payload.put("authorId", wallpaper.get("author", Document.class).getString("id"));
        payload.put("title", wallpaper.getString("title"));
        payload.put("category", wallpaper.getString("category"));
        payload.put("tags", new ArrayList<>(wallpaper.getList("tags", String.class)));
        payload.put("thumbnailUrl", thumbnail(wallpaper));
        payload.put(
                "occurredAt", wallpaper.get("updatedAt", Date.class).toInstant().toEpochMilli());
        return payload;
    }

    /** The decision of {@code catalog.wallpaper.moderated.v1}; the document is the one after the change. */
    static Map<String, Object> moderationPayload(Document wallpaper) {
        Document moderation = wallpaper.get("moderation", Document.class);
        Map<String, Object> payload = new LinkedHashMap<>();
        long version = ((Number) wallpaper.get("version")).longValue();
        UUID eventId = moderationEventId(wallpaper.getString("_id"), version);
        payload.put("eventId", eventId.toString());
        payload.put("wallpaperId", wallpaper.getString("_id"));
        payload.put("authorId", wallpaper.get("author", Document.class).getString("id"));
        payload.put("title", wallpaper.getString("title"));
        payload.put("decision", moderation.getString("decision"));
        payload.put("reason", moderation.getString("reason"));
        payload.put("moderatorId", moderation.getString("moderatorId"));
        Date decided = moderation.get("decidedAt", Date.class);
        payload.put("occurredAt", decided.toInstant().toEpochMilli());
        return payload;
    }

    /** One id for one decision: every decision raises the {@code version}, so a decision has one id however often it is built. */
    static UUID moderationEventId(String wallpaperId, long version) {
        return UUID.nameUUIDFromBytes((wallpaperId + ":MODERATED:" + version).getBytes(StandardCharsets.UTF_8));
    }

    /** One id for the publication of one wallpaper, however often it is built. */
    static UUID eventId(String wallpaperId) {
        return UUID.nameUUIDFromBytes((wallpaperId + ":PUBLISHED").getBytes(StandardCharsets.UTF_8));
    }

    private static String thumbnail(Document wallpaper) {
        List<Document> variants = wallpaper.getList("variants", Document.class);
        for (Document variant : variants) {
            if ("THUMBNAIL".equals(variant.getString("kind"))) {
                return variant.getString("url");
            }
        }
        return null;
    }

    private void send(String topic, String wallpaperId, Map<String, Object> payload) {
        SchemaLookup.Registered registered;
        try {
            registered = schemas.latest(topic);
        } catch (IOException e) {
            throw new DeliveryException("Schema Registry has no schema for " + topic, e);
        }
        byte[] value = AvroEvents.encode(registered.id(), registered.schema(), payload);
        String eventId = (String) payload.get("eventId");
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("event-id", eventId);
        headers.put("correlation-id", eventId);
        W3CTraceContextPropagator.getInstance().inject(Context.current(), headers, Map<String, String>::put);
        try {
            Future<?> sent = publisher.send(topic, wallpaperId, value, headers);
            sent.get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DeliveryException("interrupted while publishing to " + topic, e);
        } catch (ExecutionException | TimeoutException | KafkaException e) {
            throw new DeliveryException("Kafka did not take the event for " + topic, e);
        }
    }
}
