package dev.wallpaperhub.platform.kafka;

import java.io.IOException;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.DecoderFactory;

/** The reading side of {@link AvroEvents}: the Confluent wire format (a zero byte, the 4 bytes of the schema id, the Avro binary) back into a record. */
public final class AvroDecoder {

    private static final int HEADER = 5;

    private AvroDecoder() {}

    /** The id of the schema that the value was written with. */
    public static int schemaId(byte[] value) {
        if (value == null || value.length < HEADER || value[0] != 0) {
            throw new InvalidEventException("the value is not in the Confluent wire format");
        }
        return ((value[1] & 0xff) << 24) | ((value[2] & 0xff) << 16) | ((value[3] & 0xff) << 8) | (value[4] & 0xff);
    }

    /** The record, read with the schema that it was written with. */
    public static GenericRecord decode(byte[] value, Schema writer) {
        schemaId(value); // the check of the header
        try {
            return new GenericDatumReader<GenericRecord>(writer)
                    .read(null, DecoderFactory.get().binaryDecoder(value, HEADER, value.length - HEADER, null));
        } catch (IOException | RuntimeException e) {
            throw new InvalidEventException("the value does not fit its schema", e);
        }
    }
}
