package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.platform.kafka.SchemaLookup;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.BinaryDecoder;
import org.apache.avro.io.DecoderFactory;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The event of a published wallpaper, built from its document and read back with the Avro schema of contracts/avro. */
class KafkaWallpaperEventsTest {

    private static final int SCHEMA_ID = 9;
    private static final String TOPIC = KafkaWallpaperEvents.TOPIC;
    private static final String MODERATED = KafkaWallpaperEvents.MODERATED_TOPIC;
    private static final String MODERATOR = "00000000-0000-4000-8000-000000000009";

    private RecordingPublisher publisher;
    private KafkaWallpaperEvents events;

    @BeforeEach
    void setUp() {
        publisher = new RecordingPublisher();
        events = events(topic -> new SchemaLookup.Registered(SCHEMA_ID, ContractSchemas.schema(topic)), Runnable::run);
    }

    private KafkaWallpaperEvents events(SchemaLookup schemas, Executor executor) {
        return new KafkaWallpaperEvents(schemas, publisher, Duration.ofSeconds(1), executor);
    }

    private static Document wallpaper() {
        return Fixtures.published(1, "2026-12-09T10:00:00Z", "NATURE", List.of("forest", "fog"), Fixtures.ALICE, 3840);
    }

    private static GenericRecord decode(byte[] value) throws IOException {
        return decode(TOPIC, value);
    }

    private static GenericRecord decode(String topic, byte[] value) throws IOException {
        // Confluent wire format: magic byte, the 4 bytes of the schema id, then the Avro binary
        assertThat(value[0]).isZero();
        int id = ((value[1] & 0xff) << 24) | ((value[2] & 0xff) << 16) | ((value[3] & 0xff) << 8) | (value[4] & 0xff);
        assertThat(id).isEqualTo(SCHEMA_ID);
        BinaryDecoder decoder = DecoderFactory.get().binaryDecoder(value, 5, value.length - 5, null);
        return new GenericDatumReader<GenericRecord>(ContractSchemas.schema(topic)).read(null, decoder);
    }

    @Test
    void aPublishedWallpaperBecomesAnEventThatFitsTheContract() throws IOException {
        events.published(wallpaper());

        assertThat(publisher.sent).hasSize(1);
        RecordingPublisher.Sent sent = publisher.sent.get(0);
        assertThat(sent.topic()).isEqualTo(TOPIC);
        assertThat(sent.key()).isEqualTo(Fixtures.id(1));
        GenericRecord event = decode(sent.value());
        assertThat(event.get("wallpaperId").toString()).isEqualTo(Fixtures.id(1));
        assertThat(event.get("authorId").toString()).isEqualTo(Fixtures.ALICE);
        assertThat(event.get("title").toString()).isEqualTo("Wallpaper 1");
        assertThat(event.get("category").toString()).isEqualTo("NATURE");
        assertThat(((List<?>) event.get("tags")).stream().map(Object::toString)).containsExactly("forest", "fog");
        assertThat(event.get("thumbnailUrl").toString()).isEqualTo("http://localhost:9000/m/1/thumbnail.webp");
        assertThat(event.get("occurredAt"))
                .isEqualTo(Instant.parse("2026-12-09T10:00:00Z").toEpochMilli());
        assertThat(sent.headers())
                .containsEntry("event-id", event.get("eventId").toString());
        assertThat(sent.headers())
                .containsEntry("correlation-id", event.get("eventId").toString());
    }

    @Test
    void aWallpaperWithoutAThumbnailHasNoThumbnailUrl() throws IOException {
        Document document = wallpaper();
        Document full = new Document("kind", "FULL").append("url", "http://localhost:9000/m/1/f.webp");
        document.put("variants", List.of(full));

        events.published(document);

        assertThat(decode(publisher.sent.get(0).value()).get("thumbnailUrl")).isNull();
    }

    @Test
    void theSameWallpaperHasTheSameEventIdEveryTime() throws IOException {
        events.published(wallpaper());
        events.published(wallpaper());

        String first = decode(publisher.sent.get(0).value()).get("eventId").toString();
        String second = decode(publisher.sent.get(1).value()).get("eventId").toString();
        assertThat(first).isEqualTo(second);
        assertThat(first).isEqualTo(KafkaWallpaperEvents.eventId(Fixtures.id(1)).toString());
    }

    @Test
    void aBrokerThatRefusesLosesTheEventAndDoesNotThrow() {
        publisher.refuses = true;

        // must not throw: the wallpaper is published whether or not anybody hears about it
        events.published(wallpaper());

        assertThat(publisher.sent).isEmpty();
    }

    @Test
    void aBrokerThatCannotBeReachedDoesNotThrow() {
        publisher.unreachable = true;

        events.published(wallpaper());

        assertThat(publisher.sent).isEmpty();
    }

    @Test
    void aSchemaRegistryThatIsDownDoesNotThrowAndSendsNothing() {
        KafkaWallpaperEvents down = events(
                topic -> {
                    throw new IOException("registry is down");
                },
                Runnable::run);

        down.published(wallpaper());

        assertThat(publisher.sent).isEmpty();
    }

    @Test
    void aDocumentThatCannotBeBuiltIntoAnEventDoesNotThrow() {
        events.published(new Document("_id", Fixtures.id(2)));

        assertThat(publisher.sent).isEmpty();
    }

    @Test
    void anExecutorThatRefusesTheWorkDoesNotThrow() {
        Executor full = task -> {
            throw new RejectedExecutionException("full");
        };

        events(topic -> new SchemaLookup.Registered(SCHEMA_ID, ContractSchemas.schema(topic)), full)
                .published(wallpaper());

        assertThat(publisher.sent).isEmpty();
    }

    private static Document moderated(String decision, String reason, int version) {
        Document document = wallpaper();
        Date decided = Date.from(Instant.parse("2026-12-10T09:30:00Z"));
        document.put(
                "moderation",
                new Document("decision", decision)
                        .append("reason", reason)
                        .append("moderatorId", MODERATOR)
                        .append("decidedAt", decided));
        document.put("version", version);
        return document;
    }

    private String moderationEventId(int index) throws IOException {
        GenericRecord event = decode(MODERATED, publisher.sent.get(index).value());
        return event.get("eventId").toString();
    }

    @Test
    void aModerationDecisionBecomesAnEventThatFitsTheContract() throws IOException {
        events.moderated(moderated("REMOVED", "a visible watermark", 2));

        assertThat(publisher.sent).hasSize(1);
        RecordingPublisher.Sent sent = publisher.sent.get(0);
        assertThat(sent.topic()).isEqualTo(MODERATED);
        assertThat(sent.key()).isEqualTo(Fixtures.id(1));
        GenericRecord event = decode(MODERATED, sent.value());
        assertThat(event.get("wallpaperId").toString()).isEqualTo(Fixtures.id(1));
        assertThat(event.get("authorId").toString()).isEqualTo(Fixtures.ALICE);
        assertThat(event.get("title").toString()).isEqualTo("Wallpaper 1");
        assertThat(event.get("decision").toString()).isEqualTo("REMOVED");
        assertThat(event.get("reason").toString()).isEqualTo("a visible watermark");
        assertThat(event.get("moderatorId").toString()).isEqualTo(MODERATOR);
        assertThat(event.get("occurredAt"))
                .isEqualTo(Instant.parse("2026-12-10T09:30:00Z").toEpochMilli());
        String eventId = event.get("eventId").toString();
        assertThat(sent.headers()).containsEntry("event-id", eventId);
    }

    @Test
    void aDecisionWithoutAReasonHasNullAsTheReason() throws IOException {
        events.moderated(moderated("APPROVED", null, 3));

        GenericRecord event = decode(MODERATED, publisher.sent.get(0).value());
        assertThat(event.get("reason")).isNull();
    }

    @Test
    void oneDecisionHasOneEventIdAndTheNextDecisionAnotherOne() throws IOException {
        events.moderated(moderated("REMOVED", null, 2));
        events.moderated(moderated("REMOVED", null, 2));
        events.moderated(moderated("APPROVED", null, 3));

        String first = moderationEventId(0);
        String again = moderationEventId(1);
        String next = moderationEventId(2);
        UUID expected = KafkaWallpaperEvents.moderationEventId(Fixtures.id(1), 2);
        assertThat(first).isEqualTo(again);
        assertThat(first).isEqualTo(expected.toString());
        assertThat(next).isNotEqualTo(first);
    }

    @Test
    void aBrokerThatRefusesLosesTheModerationEventAndDoesNotThrow() {
        publisher.refuses = true;

        events.moderated(moderated("REMOVED", null, 2));

        assertThat(publisher.sent).isEmpty();
    }

    @Test
    void aWallpaperWithoutADecisionCannotBeBuiltIntoAnEventAndDoesNotThrow() {
        events.moderated(wallpaper());

        assertThat(publisher.sent).isEmpty();
    }
}
