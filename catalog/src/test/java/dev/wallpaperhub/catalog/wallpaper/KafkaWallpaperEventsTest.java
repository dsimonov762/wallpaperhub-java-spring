package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.platform.kafka.SchemaLookup;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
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
        // Confluent wire format: magic byte, the 4 bytes of the schema id, then the Avro binary
        assertThat(value[0]).isZero();
        int id = ((value[1] & 0xff) << 24) | ((value[2] & 0xff) << 16) | ((value[3] & 0xff) << 8) | (value[4] & 0xff);
        assertThat(id).isEqualTo(SCHEMA_ID);
        BinaryDecoder decoder = DecoderFactory.get().binaryDecoder(value, 5, value.length - 5, null);
        return new GenericDatumReader<GenericRecord>(ContractSchemas.schema(TOPIC)).read(null, decoder);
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
}
