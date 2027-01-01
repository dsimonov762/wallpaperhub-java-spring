package dev.wallpaperhub.platform.kafka.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.platform.kafka.AvroEvents;
import dev.wallpaperhub.platform.kafka.InvalidEventException;
import dev.wallpaperhub.platform.kafka.SchemaById;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.avro.Schema;
import org.apache.avro.SchemaBuilder;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the event handlers share: decoding, the claim of an event id and the reading of fields, with every failure sorted. */
class EventReaderTest {

    private static final int SCHEMA_ID = 7;

    private static final Schema ITEM =
            SchemaBuilder.record("Item").fields().requiredString("name").endRecord();

    private static final Schema EVENT = SchemaBuilder.record("Event")
            .fields()
            .requiredString("eventId")
            .optionalString("note")
            .requiredInt("count")
            .name("items")
            .type()
            .array()
            .items(ITEM)
            .noDefault()
            .name("tags")
            .type()
            .array()
            .items()
            .stringType()
            .noDefault()
            .endRecord();

    private SchemaById schemas;
    private ConsumedEvents consumed;
    private EventReader reader;

    @BeforeEach
    void setUp() throws IOException {
        schemas = mock(SchemaById.class);
        consumed = mock(ConsumedEvents.class);
        reader = new EventReader(schemas, consumed);
        when(schemas.byId(SCHEMA_ID)).thenReturn(EVENT);
    }

    private static Map<String, Object> eventJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("eventId", "e-1");
        json.put("count", 3);
        json.put("items", List.of(Map.of("name", "first"), Map.of("name", "second")));
        json.put("tags", List.of("a"));
        return json;
    }

    private static GenericRecord record(Map<String, Object> json) {
        return AvroEvents.toRecord(EVENT, json);
    }

    // decode

    @Test
    void aValueIsReadWithTheSchemaOfItsId() {
        GenericRecord event = reader.decode(AvroEvents.encode(SCHEMA_ID, EVENT, eventJson()));

        assertThat(EventReader.text(event, "eventId")).isEqualTo("e-1");
        assertThat(EventReader.number(event, "count")).isEqualTo(3);
    }

    @Test
    void aValueThatIsNotInTheWireFormatIsPermanent() {
        assertThatThrownBy(() -> reader.decode(new byte[] {1, 2, 3}))
                .isInstanceOf(PermanentException.class)
                .hasCauseInstanceOf(InvalidEventException.class);
        assertThatThrownBy(() -> reader.decode(null)).isInstanceOf(PermanentException.class);
    }

    @Test
    void bytesThatDoNotFitTheSchemaArePermanent() {
        byte[] value = AvroEvents.encode(SCHEMA_ID, EVENT, eventJson());
        byte[] cut = Arrays.copyOf(value, value.length - 4);

        assertThatThrownBy(() -> reader.decode(cut)).isInstanceOf(PermanentException.class);
    }

    @Test
    void aRegistryThatDoesNotAnswerIsRetryable() throws IOException {
        byte[] value = AvroEvents.encode(SCHEMA_ID, EVENT, eventJson());
        IOException down = new IOException("registry down");
        when(schemas.byId(SCHEMA_ID)).thenThrow(down);

        assertThatThrownBy(() -> reader.decode(value))
                .isInstanceOf(RetryableException.class)
                .hasCause(down);
    }

    @Test
    void aRegistryThatDoesNotKnowTheIdIsRetryable() throws IOException {
        byte[] value = AvroEvents.encode(SCHEMA_ID, EVENT, eventJson());
        when(schemas.byId(SCHEMA_ID)).thenThrow(new IllegalStateException("unknown schema"));

        assertThatThrownBy(() -> reader.decode(value)).isInstanceOf(RetryableException.class);
    }

    // claim and release

    @Test
    void theFirstDeliveryIsClaimedAndTheSecondIsNot() {
        when(consumed.claim("e-1")).thenReturn(true, false);

        assertThat(reader.claim("e-1")).isTrue();
        assertThat(reader.claim("e-1")).isFalse();
    }

    @Test
    void aRedisThatDoesNotAnswerForTheClaimIsRetryable() {
        IllegalStateException down = new IllegalStateException("redis down");
        when(consumed.claim("e-1")).thenThrow(down);

        assertThatThrownBy(() -> reader.claim("e-1"))
                .isInstanceOf(RetryableException.class)
                .hasCause(down);
    }

    @Test
    void aClaimIsGivenBack() {
        reader.release("e-1");

        verify(consumed).release("e-1");
    }

    @Test
    void aClaimThatCannotBeGivenBackDoesNotFailTheRetry() {
        doThrow(new IllegalStateException("redis down")).when(consumed).release("e-1");

        assertThatCode(() -> reader.release("e-1")).doesNotThrowAnyException();
    }

    // fields

    @Test
    void textIsReadAndAMissingOrNullFieldIsPermanent() {
        GenericRecord event = record(eventJson());

        assertThat(EventReader.text(event, "eventId")).isEqualTo("e-1");
        assertThatThrownBy(() -> EventReader.text(event, "note")).isInstanceOf(PermanentException.class);
        assertThatThrownBy(() -> EventReader.text(event, "nope")).isInstanceOf(PermanentException.class);
    }

    @Test
    void anOptionalTextIsNullWhenNullOrMissing() {
        Map<String, Object> json = eventJson();
        GenericRecord without = record(json);
        json.put("note", "hello");
        GenericRecord with = record(json);

        assertThat(EventReader.optionalText(without, "note")).isNull();
        assertThat(EventReader.optionalText(without, "nope")).isNull();
        assertThat(EventReader.optionalText(with, "note")).isEqualTo("hello");
    }

    @Test
    void aNumberIsReadAndAnythingElseIsPermanent() {
        GenericRecord event = record(eventJson());

        assertThat(EventReader.number(event, "count")).isEqualTo(3);
        assertThatThrownBy(() -> EventReader.number(event, "eventId")).isInstanceOf(PermanentException.class);
        assertThatThrownBy(() -> EventReader.number(event, "nope")).isInstanceOf(PermanentException.class);
    }

    @Test
    void recordsAreReadInTheirOrder() {
        List<GenericRecord> items = EventReader.records(record(eventJson()), "items");

        assertThat(items).extracting(item -> EventReader.text(item, "name")).containsExactly("first", "second");
    }

    @Test
    void anArrayOfAnythingButRecordsGivesNoRecords() {
        assertThat(EventReader.records(record(eventJson()), "tags")).isEmpty();
    }

    @Test
    void aFieldThatIsNotAnArrayIsPermanent() {
        GenericRecord event = record(eventJson());

        assertThatThrownBy(() -> EventReader.records(event, "eventId")).isInstanceOf(PermanentException.class);
        assertThatThrownBy(() -> EventReader.records(event, "nope")).isInstanceOf(PermanentException.class);
    }
}
