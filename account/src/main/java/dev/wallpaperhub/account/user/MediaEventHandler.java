package dev.wallpaperhub.account.user;

import dev.wallpaperhub.platform.kafka.AvroDecoder;
import dev.wallpaperhub.platform.kafka.InvalidEventException;
import dev.wallpaperhub.platform.kafka.SchemaById;
import dev.wallpaperhub.platform.kafka.consumer.ConsumedEvents;
import dev.wallpaperhub.platform.kafka.consumer.EventHandler;
import dev.wallpaperhub.platform.kafka.consumer.PermanentException;
import dev.wallpaperhub.platform.kafka.consumer.RetryableException;
import java.io.IOException;
import java.util.UUID;
import org.apache.avro.generic.GenericRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What account does for one {@code media.asset.processed.v1} or {@code media.asset.rejected.v1}: decode it (with the schema it was written with), skip it
 * unless the purpose is {@code AVATAR} or {@code BANNER}, claim its id so that a second delivery is skipped, and tell {@link UserService} (which changes the user only when the
 * asset is still the one the user has linked). The URL of a processed image is the one of its largest variant, as when the user links the asset. Failures are
 * sorted for the consumer: {@link RetryableException} (the registry, Redis or the database failed) and {@link PermanentException} (the event itself is wrong).
 */
class MediaEventHandler implements EventHandler {

    static final String PROCESSED = "media.asset.processed.v1";
    static final String REJECTED = "media.asset.rejected.v1";

    private static final Logger LOG = LoggerFactory.getLogger(MediaEventHandler.class);

    private final SchemaById schemas;
    private final ConsumedEvents consumed;
    private final UserService users;

    MediaEventHandler(SchemaById schemas, ConsumedEvents consumed, UserService users) {
        this.schemas = schemas;
        this.consumed = consumed;
        this.users = users;
    }

    @Override
    public void handle(String topic, byte[] value, String eventIdHeader) {
        boolean processed = PROCESSED.equals(topic);
        if (!processed && !REJECTED.equals(topic)) {
            throw new PermanentException(
                    "an event of a topic that account does not consume: " + topic, new IllegalArgumentException(topic));
        }
        GenericRecord event = decode(value);
        ImageKind kind = ImageKind.ofPurpose(text(event, "purpose"));
        if (kind == null) {
            return; // a wallpaper: not account's business, and nothing to remember about it
        }
        String eventId = eventIdHeader != null ? eventIdHeader : text(event, "eventId");
        UUID owner = userOf(event);
        String assetId = text(event, "assetId");
        String url = processed ? largestVariantUrl(event) : null;
        if (!claim(eventId)) {
            LOG.info("event {} was handled already", eventId);
            return;
        }
        try {
            boolean changed;
            if (processed) {
                changed = users.imageProcessed(owner, kind, assetId, url);
            } else {
                changed = users.imageRejected(owner, kind, assetId);
            }
            LOG.info("event {} ({}): the user was {}", eventId, topic, changed ? "changed" : "left as it was");
        } catch (RuntimeException e) {
            release(eventId);
            throw new RetryableException("the image of a user could not be stored", e);
        }
    }

    private boolean claim(String eventId) {
        try {
            return consumed.claim(eventId);
        } catch (RuntimeException e) {
            throw new RetryableException("Redis did not answer for the dedupe of an event", e);
        }
    }

    private GenericRecord decode(byte[] value) {
        try {
            int schemaId = AvroDecoder.schemaId(value);
            return AvroDecoder.decode(value, schemas.byId(schemaId));
        } catch (InvalidEventException e) {
            throw new PermanentException("the event is not valid Avro of a registered schema", e);
        } catch (IOException | RuntimeException e) {
            // Schema Registry did not answer (or did not know the id): the event may be fine, the registry may be back
            // in a moment
            throw new RetryableException("the schema of the event could not be read", e);
        }
    }

    private static UUID userOf(GenericRecord event) {
        String text = text(event, "ownerId");
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            throw new PermanentException("the ownerId of the event is not a UUID", e);
        }
    }

    /** The URL of the widest variant (then the tallest), the same rule as {@code MediaAsset.largestVariantUrl}. */
    private static String largestVariantUrl(GenericRecord event) {
        Object variants = event.hasField("variants") ? event.get("variants") : null;
        if (!(variants instanceof Iterable<?> list)) {
            throw new PermanentException("the event has no variants", new IllegalArgumentException("variants"));
        }
        GenericRecord best = null;
        for (Object item : list) {
            if (item instanceof GenericRecord variant && (best == null || larger(variant, best))) {
                best = variant;
            }
        }
        if (best == null) {
            throw new PermanentException("the event has no variant", new IllegalArgumentException("variants"));
        }
        return text(best, "url");
    }

    private static boolean larger(GenericRecord candidate, GenericRecord best) {
        int byWidth = Integer.compare(number(candidate, "width"), number(best, "width"));
        return byWidth != 0 ? byWidth > 0 : number(candidate, "height") > number(best, "height");
    }

    private static int number(GenericRecord record, String field) {
        Object value = record.hasField(field) ? record.get(field) : null;
        if (value instanceof Number number) {
            return number.intValue();
        }
        throw new PermanentException("the event has no number " + field, new IllegalArgumentException(field));
    }

    private static String text(GenericRecord record, String field) {
        Object value = record.hasField(field) ? record.get(field) : null;
        if (value == null) {
            throw new PermanentException("the event has no " + field, new IllegalArgumentException(field));
        }
        return value.toString();
    }

    private void release(String eventId) {
        try {
            consumed.release(eventId);
        } catch (RuntimeException e) {
            LOG.warn(
                    "the claim of event {} could not be given back, a retry will skip it until the claim expires",
                    eventId,
                    e);
        }
    }
}
