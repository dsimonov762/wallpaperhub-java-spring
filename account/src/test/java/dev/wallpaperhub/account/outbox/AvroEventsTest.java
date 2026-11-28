package dev.wallpaperhub.account.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.DecoderFactory;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The JSON of an outbox row becomes the bytes that consumers read with the schema of contracts/avro: wire format, values, refusals. */
class AvroEventsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID EVENT = UUID.fromString("00000000-0000-4000-8000-0000000000e1");
    private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final Instant AT = Instant.parse("2026-01-02T03:04:05.678Z");
    private static final Schema PROFILE = ContractSchemas.schema("account.user.profile-updated.v1");
    private static final Schema DELETED = ContractSchemas.schema("account.user.deleted.v1");
    private static final Schema REGISTERED = ContractSchemas.schema("account.user.registered.v1");

    /** The payload as the relay has it: written to the jsonb column and read back, so the numbers are Jackson's. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> viaJson(Map<String, Object> payload) {
        return JSON.readValue(JSON.writeValueAsString(payload), Map.class);
    }

    private static GenericRecord decode(Schema schema, byte[] bytes) throws IOException {
        // the writer's schema is the reader's: after the 5 bytes of the wire format, the record
        return new GenericDatumReader<GenericRecord>(schema)
                .read(null, DecoderFactory.get().binaryDecoder(bytes, 5, bytes.length - 5, null));
    }

    @Test
    void profileUpdatedIsWrittenInTheConfluentWireFormat() throws IOException {
        Map<String, Object> payload = UserEvents.profileUpdated(
                        EVENT, USER, "alice", "Alice", "https://cdn.example/a.png", AT)
                .payload();

        byte[] bytes = AvroEvents.encode(258, PROFILE, viaJson(payload));

        assertThat(bytes[0]).isZero(); // magic byte
        assertThat(ByteBuffer.wrap(bytes, 1, 4).getInt()).isEqualTo(258); // schema id, big-endian
        GenericRecord record = decode(PROFILE, bytes);
        assertThat(record.get("eventId")).hasToString(EVENT.toString());
        assertThat(record.get("userId")).hasToString(USER.toString());
        assertThat(record.get("username")).hasToString("alice");
        assertThat(record.get("displayName")).hasToString("Alice");
        assertThat(record.get("avatarUrl")).hasToString("https://cdn.example/a.png");
        assertThat(record.get("occurredAt")).isEqualTo(AT.toEpochMilli());
    }

    @Test
    void anAbsentAvatarIsANullUnionBranch() throws IOException {
        Map<String, Object> payload = UserEvents.profileUpdated(EVENT, USER, "alice", "Alice", null, AT)
                .payload();

        GenericRecord record = decode(PROFILE, AvroEvents.encode(1, PROFILE, viaJson(payload)));

        assertThat(record.get("avatarUrl")).isNull();
    }

    @Test
    void deletedRoundTrips() throws IOException {
        Map<String, Object> payload = UserEvents.deleted(EVENT, USER, AT).payload();

        GenericRecord record = decode(DELETED, AvroEvents.encode(2, DELETED, viaJson(payload)));

        assertThat(record.get("userId")).hasToString(USER.toString());
        assertThat(record.get("occurredAt")).isEqualTo(AT.toEpochMilli());
    }

    @Test
    void aMissingFieldTakesItsDefault() throws IOException {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", EVENT.toString());
        payload.put("userId", USER.toString());
        payload.put("username", "alice");
        payload.put("email", "alice@example.org");
        payload.put("occurredAt", AT.toEpochMilli());

        GenericRecord record = decode(REGISTERED, AvroEvents.encode(3, REGISTERED, payload)); // no locale

        assertThat(record.get("locale")).hasToString("en");
    }

    @Test
    void aFieldWithoutValueAndDefaultIsRefused() {
        Map<String, Object> payload =
                viaJson(UserEvents.deleted(EVENT, USER, AT).payload());
        payload.remove("userId");

        assertThatThrownBy(() -> AvroEvents.encode(2, DELETED, payload))
                .isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("userId");
    }

    @Test
    void aFieldThatTheSchemaDoesNotHaveIsRefused() {
        Map<String, Object> payload =
                viaJson(UserEvents.deleted(EVENT, USER, AT).payload());
        payload.put("reason", "spam");

        assertThatThrownBy(() -> AvroEvents.encode(2, DELETED, payload))
                .isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("reason");
    }

    @Test
    void aValueOfAnotherTypeIsRefusedWithoutQuotingIt() {
        Map<String, Object> payload =
                viaJson(UserEvents.deleted(EVENT, USER, AT).payload());
        payload.put("userId", 12345);
        payload.put("occurredAt", "secret-text");

        assertThatThrownBy(() -> AvroEvents.encode(2, DELETED, payload))
                .isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("userId")
                .hasMessageNotContaining("12345");
        payload.put("userId", USER.toString());
        assertThatThrownBy(() -> AvroEvents.encode(2, DELETED, payload))
                .isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("occurredAt")
                .hasMessageNotContaining("secret-text");
    }

    @Test
    void aFractionIsNotALong() {
        Map<String, Object> payload =
                viaJson(UserEvents.deleted(EVENT, USER, AT).payload());
        payload.put("occurredAt", 1.5);

        assertThatThrownBy(() -> AvroEvents.encode(2, DELETED, payload))
                .isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("occurredAt");
    }

    @Test
    void nullIsRefusedWhereTheUnionHasNoNull() {
        Map<String, Object> payload =
                viaJson(UserEvents.deleted(EVENT, USER, AT).payload());
        payload.put("userId", null);

        assertThatThrownBy(() -> AvroEvents.encode(2, DELETED, payload))
                .isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("userId");
    }
}
