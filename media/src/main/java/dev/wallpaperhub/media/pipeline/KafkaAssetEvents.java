package dev.wallpaperhub.media.pipeline;

import dev.wallpaperhub.media.MediaProperties;
import dev.wallpaperhub.platform.kafka.AvroEvents;
import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.SchemaLookup;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.common.KafkaException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link AssetEvents} on Kafka, written the way README 5.6 says: Avro in the Confluent wire format with the schema of Schema Registry (checked against it
 * before the bytes leave), the asset id as the key, and the headers {@code event-id}, {@code correlation-id} and {@code traceparent}.
 *
 * <p>There is no outbox here (the schema of media-service is the contract's, and it has none), so the event is published <em>after</em> the transaction
 * that finished the asset has committed, by the thread that did the work. If Kafka does not take it, the asset id goes to a Redis list
 * ({@code queue:media:events}) and the {@link EventRetryJob} tries again every few seconds; the event is built again from the row each time, with the same id
 * (made from the asset and the version of its row), so a consumer that dedupes on {@code event-id} sees one event even if an acknowledgement was lost. What this
 * does not survive is Kafka <em>and</em> Redis being away at the same moment: that event is lost (the log says so), and the asset stays as it is.
 */
class KafkaAssetEvents implements AssetEvents {

    static final String PROCESSED = "media.asset.processed.v1";
    static final String REJECTED = "media.asset.rejected.v1";

    /** The broker, the registry or the network did not do their part: worth trying again. Anything else (the payload does not fit the schema) is not. */
    static final class DeliveryException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        DeliveryException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger(KafkaAssetEvents.class);

    private final PipelineRepository repository;
    private final SchemaLookup schemas;
    private final EventPublisher publisher;
    private final JobQueue retries;
    private final MediaProperties media;
    private final JsonMapper mapper;
    private final Duration sendTimeout;

    KafkaAssetEvents(
            PipelineRepository repository,
            SchemaLookup schemas,
            EventPublisher publisher,
            JobQueue retries,
            MediaProperties media,
            JsonMapper mapper,
            Duration sendTimeout) {
        this.repository = repository;
        this.schemas = schemas;
        this.publisher = publisher;
        this.retries = retries;
        this.media = media;
        this.mapper = mapper;
        this.sendTimeout = sendTimeout;
    }

    @Override
    public void finished(String assetId) {
        try {
            deliver(assetId);
        } catch (DeliveryException e) {
            LOG.warn("the event of asset {} could not be published, it is tried again: {}", assetId, e.getMessage(), e);
            try {
                retries.enqueue(assetId);
            } catch (RuntimeException queueDown) {
                LOG.error(
                        "the event of asset {} is lost: Kafka and the retry queue are both unavailable",
                        assetId,
                        queueDown);
            }
        } catch (RuntimeException e) {
            LOG.error("the event of asset {} cannot be built and is not tried again", assetId, e);
        }
    }

    @Override
    public void deliver(String assetId) {
        EventAsset asset = repository.findForEvent(assetId).orElse(null);
        if (asset == null) {
            LOG.info("no event for asset {}: it is gone", assetId);
            return;
        }
        switch (asset.status()) {
            case "READY" -> send(PROCESSED, asset, processed(asset));
            case "REJECTED" -> send(REJECTED, asset, rejected(asset));
            default -> LOG.warn("no event for asset {}: it is {}", assetId, asset.status());
        }
    }

    private Map<String, Object> processed(EventAsset asset) {
        List<Object> variants = new ArrayList<>();
        for (NewVariant variant : repository.variantsOf(asset.id())) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("kind", variant.kind());
            entry.put("key", variant.key());
            entry.put("url", media.urlOf(variant.key()));
            entry.put("width", Integer.valueOf(variant.width()));
            entry.put("height", Integer.valueOf(variant.height()));
            entry.put("format", variant.format());
            entry.put("sizeBytes", Long.valueOf(variant.sizeBytes()));
            variants.add(entry);
        }
        Map<String, Object> payload = common(asset);
        payload.put("width", asset.width());
        payload.put("height", asset.height());
        payload.put("blurhash", asset.blurhash());
        payload.put("palette", colours(asset.palette()));
        payload.put("variants", variants);
        return withTime(payload, asset);
    }

    private Map<String, Object> rejected(EventAsset asset) {
        Map<String, Object> payload = common(asset);
        payload.put("reasonCode", asset.rejectReason());
        payload.put("detail", null); // the reason is all that is stored; the detail went to the log of the job
        return withTime(payload, asset);
    }

    private static Map<String, Object> common(EventAsset asset) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", eventId(asset).toString());
        payload.put("assetId", asset.id());
        payload.put("ownerId", asset.ownerId().toString());
        payload.put("purpose", asset.purpose());
        return payload;
    }

    private static Map<String, Object> withTime(Map<String, Object> payload, EventAsset asset) {
        payload.put("occurredAt", Long.valueOf(asset.updatedAt().toEpochMilli()));
        return payload;
    }

    /** One id for one transition of one asset, however often it is built: what a consumer dedupes on. */
    static UUID eventId(EventAsset asset) {
        String name = asset.id() + ":" + asset.status() + ":" + asset.version();
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    }

    private List<?> colours(String paletteJson) {
        if (paletteJson == null) {
            return List.of();
        }
        return mapper.readValue(paletteJson, List.class);
    }

    private void send(String topic, EventAsset asset, Map<String, Object> payload) {
        SchemaLookup.Registered registered;
        try {
            registered = schemas.latest(topic);
        } catch (IOException e) {
            throw new DeliveryException("Schema Registry has no schema for " + topic, e);
        }
        // a payload that does not fit the schema is an InvalidEventException: not a DeliveryException, so it is not
        // retried
        byte[] value = AvroEvents.encode(registered.id(), registered.schema(), payload);
        String eventId = eventId(asset).toString();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("event-id", eventId);
        headers.put("correlation-id", eventId);
        W3CTraceContextPropagator.getInstance().inject(Context.current(), headers, Map<String, String>::put);
        try {
            Future<?> sent = publisher.send(topic, asset.id(), value, headers);
            sent.get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DeliveryException("interrupted while publishing to " + topic, e);
        } catch (ExecutionException | TimeoutException | KafkaException e) {
            throw new DeliveryException("Kafka did not take the event for " + topic, e);
        }
    }
}
