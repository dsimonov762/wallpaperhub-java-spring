package dev.wallpaperhub.platform.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.Test;

/** The reading side of the wire format, against what {@link AvroEvents} writes. */
class AvroDecoderTest {

    private static final String TOPIC = "account.user.deleted.v1";

    private static byte[] deleted(int schemaId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", "5c1a0b2e-0000-4000-8000-000000000001");
        payload.put("userId", "00000000-0000-4000-8000-000000000002");
        payload.put(
                "occurredAt", Long.valueOf(Instant.parse("2026-12-02T10:00:00Z").toEpochMilli()));
        return AvroEvents.encode(schemaId, ContractSchemas.schema(TOPIC), payload);
    }

    @Test
    void whatWasEncodedIsReadBackWithTheSchemaIdAndTheFields() {
        byte[] value = deleted(42);

        assertThat(AvroDecoder.schemaId(value)).isEqualTo(42);
        GenericRecord record = AvroDecoder.decode(value, ContractSchemas.schema(TOPIC));
        assertThat(record.get("eventId")).hasToString("5c1a0b2e-0000-4000-8000-000000000001");
        assertThat(record.get("userId")).hasToString("00000000-0000-4000-8000-000000000002");
        assertThat(record.get("occurredAt"))
                .isEqualTo(Instant.parse("2026-12-02T10:00:00Z").toEpochMilli());
    }

    @Test
    void aSchemaIdAboveTheSignedByteRangeSurvives() {
        assertThat(AvroDecoder.schemaId(deleted(70_000))).isEqualTo(70_000);
    }

    @Test
    void aValueThatIsNotInTheWireFormatIsInvalid() {
        assertThatThrownBy(() -> AvroDecoder.schemaId(new byte[] {1, 0, 0, 0, 7, 1}))
                .isInstanceOf(InvalidEventException.class);
        assertThatThrownBy(() -> AvroDecoder.schemaId(new byte[] {0, 0})).isInstanceOf(InvalidEventException.class);
        assertThatThrownBy(() -> AvroDecoder.schemaId(null)).isInstanceOf(InvalidEventException.class);
    }

    @Test
    void bytesThatDoNotFitTheSchemaAreInvalid() {
        byte[] cut = deleted(7);
        byte[] shorter = Arrays.copyOf(cut, cut.length - 6);

        assertThatThrownBy(() -> AvroDecoder.decode(shorter, ContractSchemas.schema(TOPIC)))
                .isInstanceOf(InvalidEventException.class);
    }
}
