package dev.wallpaperhub.media.users;

import dev.wallpaperhub.media.asset.OwnerAssets;
import dev.wallpaperhub.platform.kafka.AvroDecoder;
import dev.wallpaperhub.platform.kafka.InvalidEventException;
import dev.wallpaperhub.platform.kafka.SchemaById;
import java.io.IOException;
import java.util.UUID;
import org.apache.avro.generic.GenericRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What media does for one {@code account.user.deleted.v1}: decode it (with the schema it was written with), claim its id so that a second delivery is skipped, and remove
 * everything the user owns. Failures are sorted for the consumer: {@link Retryable} (the registry, Redis, the database or the storage failed: another try may work) and
 * {@link Permanent} (the event itself is wrong: no try will work, it goes to the dead-letter topic).
 */
class UserDeletedHandler {

    /** Another try may work. */
    static final class Retryable extends RuntimeException {

        private static final long serialVersionUID = 1L;

        Retryable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** No try will work. */
    static final class Permanent extends RuntimeException {

        private static final long serialVersionUID = 1L;

        Permanent(String message, Throwable cause) {
            super(message, cause);
        }
    }

    enum Outcome {
        REMOVED,
        DUPLICATE
    }

    private static final Logger LOG = LoggerFactory.getLogger(UserDeletedHandler.class);

    private final SchemaById schemas;
    private final ConsumedEvents consumed;
    private final OwnerAssets assets;

    UserDeletedHandler(SchemaById schemas, ConsumedEvents consumed, OwnerAssets assets) {
        this.schemas = schemas;
        this.consumed = consumed;
        this.assets = assets;
    }

    /** @param eventIdHeader the {@code event-id} header of the record, or null: then the {@code eventId} of the payload is used */
    Outcome handle(byte[] value, String eventIdHeader) {
        GenericRecord event = decode(value);
        String eventId = eventIdHeader != null ? eventIdHeader : text(event, "eventId");
        UUID user = userOf(event);
        boolean first;
        try {
            first = consumed.claim(eventId);
        } catch (RuntimeException e) {
            throw new Retryable("Redis did not answer for the dedupe of an event", e);
        }
        if (!first) {
            LOG.info("event {} was handled already", eventId);
            return Outcome.DUPLICATE;
        }
        try {
            assets.removeAllOf(user);
        } catch (RuntimeException e) {
            release(eventId);
            throw new Retryable("the assets of a deleted user could not be removed", e);
        }
        return Outcome.REMOVED;
    }

    private GenericRecord decode(byte[] value) {
        try {
            int schemaId = AvroDecoder.schemaId(value);
            return AvroDecoder.decode(value, schemas.byId(schemaId));
        } catch (InvalidEventException e) {
            throw new Permanent("the event is not valid Avro of a registered schema", e);
        } catch (IOException | RuntimeException e) {
            // Schema Registry did not answer (or did not know the id): the event may be fine, the registry may be back
            // in a moment
            throw new Retryable("the schema of the event could not be read", e);
        }
    }

    private static UUID userOf(GenericRecord event) {
        String text = text(event, "userId");
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            throw new Permanent("the userId of the event is not a UUID", e);
        }
    }

    private static String text(GenericRecord event, String field) {
        Object value = event.hasField(field) ? event.get(field) : null;
        if (value == null) {
            throw new Permanent("the event has no " + field, new IllegalArgumentException(field));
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
