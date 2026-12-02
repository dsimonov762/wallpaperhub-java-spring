package dev.wallpaperhub.media.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import dev.wallpaperhub.media.MediaProperties;
import dev.wallpaperhub.media.asset.PostgresSupport;
import dev.wallpaperhub.platform.kafka.SchemaLookup;
import dev.wallpaperhub.platform.problem.AppException;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.BinaryDecoder;
import org.apache.avro.io.DecoderFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** The events of a finished asset, built from a real PostgreSQL row and read back with the Avro schemas of contracts/avro. */
@EnabledIf("dev.wallpaperhub.media.asset.PostgresSupport#dockerAvailable")
class KafkaAssetEventsTest {

    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final int SCHEMA_ID = 7;

    private JdbcClient jdbc;
    private RecordingPublisher publisher;
    private JobQueue retries;
    private SchemaLookup schemas;
    private KafkaAssetEvents events;

    @BeforeEach
    void setUp() {
        DataSource dataSource = PostgresSupport.dataSource();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("delete from media_variant").update();
        jdbc.sql("delete from media_asset").update();
        publisher = new RecordingPublisher();
        retries = mock(JobQueue.class);
        schemas = topic -> new SchemaLookup.Registered(SCHEMA_ID, ContractSchemas.schema(topic));
        events = events(schemas);
    }

    private KafkaAssetEvents events(SchemaLookup lookup) {
        PipelineRepository repository = new PipelineRepository(
                jdbc, new TransactionTemplate(new DataSourceTransactionManager(PostgresSupport.dataSource())));
        return new KafkaAssetEvents(
                repository,
                lookup,
                publisher,
                retries,
                new MediaProperties("http://localhost:9000/wallpaperhub-media/"),
                JsonMapper.builder().build(),
                Duration.ofSeconds(1));
    }

    private static String id(int n) {
        return "ast_" + String.format("%026d", n);
    }

    private void ready(int n) {
        jdbc.sql("""
                        insert into media_asset (id, owner_id, purpose, status, original_key, content_type, size_bytes, sha256,
                                                 width, height, blurhash, palette, created_at, updated_at)
                        values (:id, :owner, 'WALLPAPER', 'READY', :key, 'image/png', 10, repeat('a', 64), 3840, 2160,
                                'LKO2?U%2Tw=w]~RBVZRi};RPxuwH', cast('["#2b3a2f","#8aa08c"]' as jsonb),
                                now() - interval '1 minute', '2026-12-02T10:00:00Z')
                        """)
                .param("id", id(n))
                .param("owner", ALICE)
                .param("key", "wallpaper/2026/12/" + id(n) + "/original.png")
                .update();
        variant(n, "THUMBNAIL", 320, 180, 4000);
        variant(n, "PREVIEW", 1280, 720, 40000);
        variant(n, "FULL", 3840, 2160, 400000);
    }

    private void variant(int n, String kind, int width, int height, long size) {
        jdbc.sql("""
                        insert into media_variant (asset_id, kind, key, width, height, format, size_bytes)
                        values (:asset, :kind, :key, :width, :height, 'webp', :size)
                        """)
                .param("asset", id(n))
                .param("kind", kind)
                .param("key", "wallpaper/2026/12/" + id(n) + "/" + kind.toLowerCase(Locale.ROOT) + ".webp")
                .param("width", Integer.valueOf(width))
                .param("height", Integer.valueOf(height))
                .param("size", Long.valueOf(size))
                .update();
    }

    private void rejected(int n, String reason) {
        jdbc.sql("""
                        insert into media_asset (id, owner_id, purpose, status, original_key, content_type, size_bytes, sha256,
                                                 reject_reason, created_at, updated_at)
                        values (:id, :owner, 'WALLPAPER', 'REJECTED', :key, 'image/png', 10, repeat('b', 64), :reason,
                                now() - interval '1 minute', '2026-12-02T10:00:00Z')
                        """)
                .param("id", id(n))
                .param("owner", ALICE)
                .param("key", "wallpaper/2026/12/" + id(n) + "/original.png")
                .param("reason", reason)
                .update();
    }

    private static String eventIdOf(RecordingPublisher.Sent sent) throws IOException {
        return decode(sent.topic(), sent.value()).get("eventId").toString();
    }

    private static GenericRecord decode(String topic, byte[] value) throws IOException {
        // Confluent wire format: magic byte, the 4 bytes of the schema id, then the Avro binary
        assertThat(value[0]).isZero();
        assertThat(((value[1] & 0xff) << 24) | ((value[2] & 0xff) << 16) | ((value[3] & 0xff) << 8) | (value[4] & 0xff))
                .isEqualTo(SCHEMA_ID);
        BinaryDecoder decoder = DecoderFactory.get().binaryDecoder(value, 5, value.length - 5, null);
        return new GenericDatumReader<GenericRecord>(ContractSchemas.schema(topic)).read(null, decoder);
    }

    @Test
    void aReadyAssetBecomesAProcessedEventThatFitsTheContract() throws IOException {
        ready(1);

        events.finished(id(1));

        assertThat(publisher.sent).hasSize(1);
        RecordingPublisher.Sent sent = publisher.sent.get(0);
        assertThat(sent.topic()).isEqualTo("media.asset.processed.v1");
        assertThat(sent.key()).isEqualTo(id(1));
        GenericRecord event = decode(sent.topic(), sent.value());
        assertThat(event.get("assetId").toString()).isEqualTo(id(1));
        assertThat(event.get("ownerId").toString()).isEqualTo(ALICE.toString());
        assertThat(event.get("purpose").toString()).isEqualTo("WALLPAPER");
        assertThat(event.get("width")).isEqualTo(3840);
        assertThat(event.get("height")).isEqualTo(2160);
        assertThat(event.get("blurhash").toString()).isEqualTo("LKO2?U%2Tw=w]~RBVZRi};RPxuwH");
        assertThat(((List<?>) event.get("palette")).stream().map(Object::toString))
                .containsExactly("#2b3a2f", "#8aa08c");
        assertThat(event.get("occurredAt"))
                .isEqualTo(Instant.parse("2026-12-02T10:00:00Z").toEpochMilli());
        List<?> variants = (List<?>) event.get("variants");
        assertThat(variants).hasSize(3);
        GenericRecord thumbnail = (GenericRecord) variants.get(0);
        assertThat(thumbnail.get("kind").toString()).isEqualTo("THUMBNAIL");
        assertThat(thumbnail.get("key").toString()).isEqualTo("wallpaper/2026/12/" + id(1) + "/thumbnail.webp");
        assertThat(thumbnail.get("url").toString())
                .isEqualTo("http://localhost:9000/wallpaperhub-media/wallpaper/2026/12/" + id(1) + "/thumbnail.webp");
        assertThat(thumbnail.get("width")).isEqualTo(320);
        assertThat(thumbnail.get("format").toString()).isEqualTo("webp");
        assertThat(thumbnail.get("sizeBytes")).isEqualTo(4000L);
        assertThat(sent.headers())
                .containsEntry("event-id", event.get("eventId").toString());
        assertThat(sent.headers()).containsKey("correlation-id");
    }

    @Test
    void aRejectedAssetBecomesARejectedEventWithItsReasonCode() throws IOException {
        rejected(2, "DUPLICATE");

        events.finished(id(2));

        assertThat(publisher.sent).hasSize(1);
        RecordingPublisher.Sent sent = publisher.sent.get(0);
        assertThat(sent.topic()).isEqualTo("media.asset.rejected.v1");
        GenericRecord event = decode(sent.topic(), sent.value());
        assertThat(event.get("assetId").toString()).isEqualTo(id(2));
        assertThat(event.get("reasonCode").toString()).isEqualTo("DUPLICATE");
        assertThat(event.get("detail")).isNull();
    }

    @Test
    void theSameTransitionHasTheSameEventIdEveryTimeItIsBuilt() throws IOException {
        ready(1);

        events.finished(id(1));
        events.finished(id(1));

        assertThat(publisher.sent).hasSize(2);
        String first = eventIdOf(publisher.sent.get(0));
        String second = eventIdOf(publisher.sent.get(1));
        assertThat(first).isEqualTo(second);
    }

    @Test
    void anAssetThatIsStillProcessingOrGoneGetsNoEvent() {
        jdbc.sql("""
                        insert into media_asset (id, owner_id, purpose, status, original_key, content_type, size_bytes, sha256,
                                                 created_at, updated_at)
                        values (:id, :owner, 'WALLPAPER', 'PROCESSING', 'wallpaper/2026/12/x/original.png', 'image/png', 10,
                                repeat('c', 64), now(), now())
                        """).param("id", id(3)).param("owner", ALICE).update();

        events.finished(id(3));
        events.finished(id(4));

        assertThat(publisher.sent).isEmpty();
        verify(retries, never()).enqueue(any());
    }

    @Test
    void aBrokerThatRefusesLeavesTheEventInTheRetryQueue() {
        ready(1);
        publisher.refuses = true;

        events.finished(id(1));

        verify(retries).enqueue(id(1));
        assertThatThrownBy(() -> events.deliver(id(1))).isInstanceOf(KafkaAssetEvents.DeliveryException.class);
    }

    @Test
    void aBrokerThatCannotBeReachedLeavesTheEventInTheRetryQueue() {
        ready(1);
        publisher.unreachable = true;

        events.finished(id(1));

        verify(retries).enqueue(id(1));
    }

    @Test
    void aSchemaRegistryThatIsDownLeavesTheEventInTheRetryQueue() {
        ready(1);
        events = events(topic -> {
            throw new IOException("registry is down");
        });

        events.finished(id(1));

        assertThat(publisher.sent).isEmpty();
        verify(retries).enqueue(id(1));
    }

    @Test
    void finishedNeverThrowsEvenWhenTheRetryQueueIsDownToo() {
        ready(1);
        publisher.unreachable = true;
        doThrow(AppException.dependencyDown("redis")).when(retries).enqueue(any());

        events.finished(id(1)); // must not throw: the asset is finished whether or not anybody hears about it

        assertThat(publisher.sent).isEmpty();
    }

    @Test
    void aPayloadThatDoesNotFitTheSchemaIsNotRetried() {
        ready(1);
        // a registry whose schema has a field that the event does not have, and no default for it
        events = events(topic ->
                new SchemaLookup.Registered(SCHEMA_ID, ContractSchemas.schema("catalog.wallpaper.published.v1")));

        events.finished(id(1));

        assertThat(publisher.sent).isEmpty();
        verify(retries, never()).enqueue(any());
    }
}
