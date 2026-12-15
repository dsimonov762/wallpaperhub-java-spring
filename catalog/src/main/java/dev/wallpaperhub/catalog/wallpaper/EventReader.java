package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.kafka.AvroDecoder;
import dev.wallpaperhub.platform.kafka.InvalidEventException;
import dev.wallpaperhub.platform.kafka.SchemaById;
import dev.wallpaperhub.platform.kafka.consumer.ConsumedEvents;
import dev.wallpaperhub.platform.kafka.consumer.PermanentException;
import dev.wallpaperhub.platform.kafka.consumer.RetryableException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.avro.generic.GenericRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What the event handlers of catalog have in common: decoding a message with the schema it was written with, claiming an event id
 * (so that a second delivery is skipped) and reading fields, with every failure sorted for the consumer: {@link RetryableException}
 * (the registry or Redis did not answer: the event may be fine) or {@link PermanentException} (the event itself is wrong).
 */
final class EventReader {

    private static final Logger LOG = LoggerFactory.getLogger(EventReader.class);

    private final SchemaById schemas;
    private final ConsumedEvents consumed;

    EventReader(SchemaById schemas, ConsumedEvents consumed) {
        this.schemas = schemas;
        this.consumed = consumed;
    }

    GenericRecord decode(byte[] value) {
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

    /** True for the first delivery of an event id; false when it was handled already. */
    boolean claim(String eventId) {
        try {
            return consumed.claim(eventId);
        } catch (RuntimeException e) {
            throw new RetryableException("Redis did not answer for the dedupe of an event", e);
        }
    }

    /** Gives a claim back after a failure, so that the retry is not skipped. */
    void release(String eventId) {
        try {
            consumed.release(eventId);
        } catch (RuntimeException e) {
            LOG.warn(
                    "the claim of event {} could not be given back, a retry will skip it until the claim expires",
                    eventId,
                    e);
        }
    }

    static String text(GenericRecord record, String field) {
        String value = optionalText(record, field);
        if (value == null) {
            throw new PermanentException("the event has no " + field, new IllegalArgumentException(field));
        }
        return value;
    }

    /** A field that may be null (a union with null in the schema), or missing. */
    static String optionalText(GenericRecord record, String field) {
        Object value = record.hasField(field) ? record.get(field) : null;
        return value == null ? null : value.toString();
    }

    static int number(GenericRecord record, String field) {
        Object value = record.hasField(field) ? record.get(field) : null;
        if (value instanceof Number number) {
            return number.intValue();
        }
        throw new PermanentException("the event has no number " + field, new IllegalArgumentException(field));
    }

    static List<GenericRecord> records(GenericRecord event, String field) {
        Object items = event.hasField(field) ? event.get(field) : null;
        if (!(items instanceof Iterable<?> list)) {
            throw new PermanentException("the event has no " + field, new IllegalArgumentException(field));
        }
        List<GenericRecord> records = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof GenericRecord record) {
                records.add(record);
            }
        }
        return records;
    }
}
