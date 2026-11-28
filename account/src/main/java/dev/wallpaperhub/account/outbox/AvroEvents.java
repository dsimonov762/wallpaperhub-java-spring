package dev.wallpaperhub.account.outbox;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.EncoderFactory;

/**
 * JSON form of an event to Avro binary in the Confluent wire format (magic byte 0, the 4-byte big-endian id of the schema in
 * Schema Registry, the Avro binary), which is what every consumer of the topics expects. The JSON is read against the schema that
 * the registry holds for the topic, so a payload that does not fit it is refused here, before it reaches Kafka:
 *
 * <ul>
 *   <li>a field that the schema does not know, a field without a value and without a default, or a value of another type is an
 *       {@link InvalidEventException};
 *   <li>a union such as {@code ["null","string"]} is written as plain JSON ({@code null} or {@code "x"}), not as {@code {"string":"x"}};
 *   <li>a logical type such as {@code timestamp-millis} is its underlying {@code long}.
 * </ul>
 *
 * Only the Avro types of contracts/avro are supported (record, string, int, long, float, double, boolean, enum, array, map and
 * unions of them); another type is refused rather than guessed.
 */
public final class AvroEvents {

    private static final byte MAGIC = 0;

    private AvroEvents() {}

    /** The bytes of a Kafka record value. */
    public static byte[] encode(int schemaId, Schema schema, Map<String, Object> json) {
        GenericRecord record = toRecord(schema, json);
        ByteArrayOutputStream out = new ByteArrayOutputStream(256);
        out.write(MAGIC);
        out.write(schemaId >>> 24);
        out.write(schemaId >>> 16);
        out.write(schemaId >>> 8);
        out.write(schemaId);
        try {
            BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(out, null);
            new GenericDatumWriter<GenericRecord>(schema).write(record, encoder);
            encoder.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e); // a ByteArrayOutputStream does not fail
        }
        return out.toByteArray();
    }

    static GenericRecord toRecord(Schema schema, Map<String, Object> json) {
        if (schema.getType() != Schema.Type.RECORD) {
            throw new InvalidEventException("the schema of an event must be a record, not " + schema.getType());
        }
        return (GenericRecord) convert(schema, json, schema.getName());
    }

    private static Object convert(Schema schema, Object value, String path) {
        switch (schema.getType()) {
            case RECORD:
                return record(schema, value, path);
            case UNION:
                return union(schema, value, path);
            case STRING:
                if (value instanceof String s) {
                    return s;
                }
                throw wrong(path, "a string", value);
            case INT:
                return integral(path, value, Integer.MIN_VALUE, Integer.MAX_VALUE)
                        .intValue();
            case LONG:
                return integral(path, value, Long.MIN_VALUE, Long.MAX_VALUE).longValue();
            case FLOAT:
                return number(path, value).floatValue();
            case DOUBLE:
                return number(path, value).doubleValue();
            case BOOLEAN:
                if (value instanceof Boolean b) {
                    return b;
                }
                throw wrong(path, "a boolean", value);
            case ENUM:
                if (value instanceof String s && schema.hasEnumSymbol(s)) {
                    return new GenericData.EnumSymbol(schema, s);
                }
                throw wrong(path, "one of " + schema.getEnumSymbols(), value);
            case ARRAY:
                return array(schema, value, path);
            case MAP:
                return map(schema, value, path);
            case NULL:
                if (value == null) {
                    return null;
                }
                throw wrong(path, "null", value);
            default:
                throw new InvalidEventException(path + ": the Avro type " + schema.getType() + " is not supported");
        }
    }

    private static GenericRecord record(Schema schema, Object value, String path) {
        Map<String, Object> json = asMap(path, value);
        Set<String> unknown = new HashSet<>(json.keySet());
        GenericRecord record = new GenericData.Record(schema);
        for (Schema.Field field : schema.getFields()) {
            String fieldPath = path + "." + field.name();
            unknown.remove(field.name());
            if (json.containsKey(field.name())) {
                record.put(field.pos(), convert(field.schema(), json.get(field.name()), fieldPath));
            } else if (field.hasDefaultValue()) {
                record.put(field.pos(), GenericData.get().getDefaultValue(field));
            } else {
                throw new InvalidEventException(fieldPath + ": missing, and the schema has no default for it");
            }
        }
        if (!unknown.isEmpty()) {
            throw new InvalidEventException(path + ": fields that the schema does not have: "
                    + new ArrayList<>(unknown).stream().sorted().toList());
        }
        return record;
    }

    private static Object union(Schema schema, Object value, String path) {
        if (value == null) {
            if (schema.getTypes().stream().anyMatch(t -> t.getType() == Schema.Type.NULL)) {
                return null;
            }
            throw wrong(path, "a value (the union has no null)", null);
        }
        InvalidEventException last = null;
        for (Schema branch : schema.getTypes()) {
            if (branch.getType() == Schema.Type.NULL) {
                continue;
            }
            try {
                return convert(branch, value, path);
            } catch (InvalidEventException e) {
                last = e; // try the next branch
            }
        }
        throw last != null ? last : wrong(path, "a value of the union", value);
    }

    private static List<Object> array(Schema schema, Object value, String path) {
        if (!(value instanceof List<?> items)) {
            throw wrong(path, "an array", value);
        }
        List<Object> converted = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            converted.add(convert(schema.getElementType(), items.get(i), path + "[" + i + "]"));
        }
        return converted;
    }

    private static Map<String, Object> map(Schema schema, Object value, String path) {
        Map<String, Object> source = asMap(path, value);
        Map<String, Object> converted = new LinkedHashMap<>();
        source.forEach((key, item) -> converted.put(key, convert(schema.getValueType(), item, path + "." + key)));
        return converted;
    }

    @SuppressWarnings("unchecked") // the keys of a JSON object are strings
    private static Map<String, Object> asMap(String path, Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        throw wrong(path, "an object", value);
    }

    private static Number number(String path, Object value) {
        if (value instanceof Number n) {
            return n;
        }
        throw wrong(path, "a number", value);
    }

    private static Number integral(String path, Object value, long min, long max) {
        Number n = number(path, value);
        try {
            long exact = new BigDecimal(n.toString()).longValueExact();
            if (exact < min || exact > max) {
                throw wrong(path, "an integer between " + min + " and " + max, value);
            }
            return exact;
        } catch (ArithmeticException | NumberFormatException e) {
            throw wrong(path, "an integer", value);
        }
    }

    /** Names the field and the kind of value, never the value itself: it can be personal data. */
    private static InvalidEventException wrong(String path, String expected, Object value) {
        String found = value == null ? "null" : value.getClass().getSimpleName();
        return new InvalidEventException(path + ": expected " + expected + ", found " + found);
    }
}
