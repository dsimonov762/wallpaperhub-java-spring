package dev.wallpaperhub.media.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.wallpaperhub.media.metrics.RecordedMetrics;
import dev.wallpaperhub.platform.problem.AppException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.json.JsonMapper;

/** The upload on a real PostgreSQL with the schema of contracts/db-schema and an object storage in memory. */
@EnabledIf("dev.wallpaperhub.media.asset.PostgresSupport#dockerAvailable")
class UploadServiceTest {

    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-29T10:00:00Z"), ZoneOffset.UTC);

    private JdbcClient jdbc;
    private FakeStorage storage;
    private FakeIdempotency idempotency;
    private FakeQueue queue;
    private UploadService service;
    private RecordedMetrics recorded;

    @BeforeEach
    void setUp() {
        DataSource dataSource = PostgresSupport.dataSource();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("delete from media_variant").update();
        jdbc.sql("delete from media_asset").update();
        recorded = new RecordedMetrics();
        storage = new FakeStorage();
        idempotency = new FakeIdempotency();
        queue = new FakeQueue();
        service = new UploadService(
                new MediaRepository(jdbc, PostgresSupport.auditTrail(jdbc, dataSource)),
                storage,
                CLOCK,
                idempotency,
                JsonMapper.builder().build(),
                queue,
                recorded.metrics());
    }

    private static MockMultipartFile file(byte[] content) {
        // the name and the content type the client claims are never looked at
        return new MockMultipartFile("file", "picture.jpg", "image/jpeg", content);
    }

    private Map<String, Object> row(String id) {
        return jdbc.sql("select * from media_asset where id = :id")
                .param("id", id)
                .query()
                .singleRow();
    }

    @Test
    void aPngIsStoredAndAnAssetIsProcessing() throws Exception {
        byte[] png = ImageSnifferTest.png();

        UploadAccepted accepted = service.upload(ALICE, Purpose.WALLPAPER, file(png), null);

        assertThat(accepted.status()).isEqualTo("PROCESSING");
        assertThat(accepted.assetId()).matches("^ast_[0-9A-HJKMNP-TV-Z]{26}$");
        Map<String, Object> row = row(accepted.assetId());
        String key = "wallpaper/2026/11/" + accepted.assetId() + "/original.png";
        assertThat(row)
                .containsEntry("owner_id", ALICE)
                .containsEntry("purpose", "WALLPAPER")
                .containsEntry("status", "PROCESSING")
                .containsEntry("original_key", key)
                .containsEntry("content_type", "image/png")
                .containsEntry("size_bytes", (long) png.length)
                .containsEntry("version", 0L);
        assertThat(row.get("width")).isNull();
        assertThat(row.get("sha256"))
                .isEqualTo(HexFormat.of()
                        .formatHex(MessageDigest.getInstance("SHA-256").digest(png)));
        FakeStorage.Stored stored = storage.originals.get("ORIGINALS/" + key);
        assertThat(stored.data()).isEqualTo(png);
        assertThat(stored.contentType()).isEqualTo("image/png");
    }

    @Test
    void theTypeIsTheContentNotTheNameTheClientSent() {
        UploadAccepted accepted = service.upload(ALICE, Purpose.AVATAR, file(ImageSnifferTest.webp()), null);

        assertThat(row(accepted.assetId())).containsEntry("content_type", "image/webp");
    }

    @Test
    void aFileThatIsNotAnImageIsRefusedAndNothingIsKept() {
        MockMultipartFile text =
                new MockMultipartFile("file", "a.png", "image/png", "not an image".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.upload(ALICE, Purpose.WALLPAPER, text, null))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(415);
                    assertThat(e.code()).isEqualTo("media.unsupported-type");
                });
        assertThat(storage.originals).isEmpty();
        assertThat(jdbc.sql("select count(*) from media_asset")
                        .query(Long.class)
                        .single())
                .isZero();
    }

    @Test
    void avifIsOnlyForWallpapers() {
        byte[] avif = ImageSnifferTest.ftyp("avif", "mif1");

        assertThatThrownBy(() -> service.upload(ALICE, Purpose.AVATAR, file(avif), null))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(415);
                    assertThat(e.args().get("allowed")).isEqualTo("image/jpeg, image/png, image/webp");
                });
        assertThat(service.upload(ALICE, Purpose.WALLPAPER, file(avif), null).status())
                .isEqualTo("PROCESSING");
    }

    @Test
    void theLimitOfThePurposeIsEnforcedBeforeAnythingIsStored() {
        byte[] big = new byte[5_000_001];
        System.arraycopy(ImageSnifferTest.png(), 0, big, 0, 8);

        assertThatThrownBy(() -> service.upload(ALICE, Purpose.AVATAR, file(big), null))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(413);
                    assertThat(e.code()).isEqualTo("media.file-too-large");
                    assertThat(e.args()).containsEntry("maxSize", 5);
                });
        // the same file is fine as a wallpaper (30 MB)
        assertThat(service.upload(ALICE, Purpose.WALLPAPER, file(big), null).assetId())
                .startsWith("ast_");
        assertThat(storage.originals).hasSize(1);
    }

    @Test
    void aStorageThatCannotBeReachedIsA503AndNoRowIsWritten() {
        storage.down = true;

        assertThatThrownBy(() -> service.upload(ALICE, Purpose.WALLPAPER, file(ImageSnifferTest.png()), null))
                .isInstanceOfSatisfying(
                        AppException.class, e -> assertThat(e.status()).isEqualTo(503));
        assertThat(jdbc.sql("select count(*) from media_asset")
                        .query(Long.class)
                        .single())
                .isZero();
    }

    private long rows() {
        return jdbc.sql("select count(*) from media_asset").query(Long.class).single();
    }

    @Test
    void theSameRequestWithTheSameKeyGetsTheFirstAnswerAndStoresNothingTwice() {
        byte[] png = ImageSnifferTest.png();

        UploadAccepted first = service.upload(ALICE, Purpose.WALLPAPER, file(png), "retry-1");
        UploadAccepted second = service.upload(ALICE, Purpose.WALLPAPER, file(png), "retry-1");

        assertThat(second).isEqualTo(first);
        assertThat(rows()).isEqualTo(1);
        assertThat(storage.originals).hasSize(1);
    }

    @Test
    void theSameKeyForAnotherFileOrAnotherPurposeIsRefused() {
        service.upload(ALICE, Purpose.WALLPAPER, file(ImageSnifferTest.png()), "retry-2");

        assertThatThrownBy(() -> service.upload(ALICE, Purpose.WALLPAPER, file(ImageSnifferTest.jpeg()), "retry-2"))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo("idempotency.key-reused");
                });
        assertThatThrownBy(() -> service.upload(ALICE, Purpose.AVATAR, file(ImageSnifferTest.png()), "retry-2"))
                .isInstanceOfSatisfying(
                        AppException.class, e -> assertThat(e.code()).isEqualTo("idempotency.key-reused"));
        assertThat(rows()).isEqualTo(1);
    }

    @Test
    void aRetryWhileTheFirstRequestStillRunsIsRefused() {
        // the first request has claimed the key and has not finished
        byte[] png = ImageSnifferTest.png();
        String contentHash = HexFormat.of().formatHex(sha256(png));
        String requestHash = HexFormat.of()
                .formatHex(sha256(("POST /api/v1/media WALLPAPER " + contentHash).getBytes(StandardCharsets.UTF_8)));
        idempotency.claim(ALICE.toString(), "running", requestHash);

        assertThatThrownBy(() -> service.upload(ALICE, Purpose.WALLPAPER, file(png), "running"))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo("idempotency.in-progress");
                });
        assertThat(rows()).isZero();
    }

    @Test
    void aFailedRequestGivesTheKeyBackSoTheRetryRuns() {
        storage.down = true;
        MockMultipartFile png = file(ImageSnifferTest.png());
        assertThatThrownBy(() -> service.upload(ALICE, Purpose.WALLPAPER, png, "again"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("status", 503);
        assertThat(idempotency.holds(ALICE.toString(), "again")).isFalse();

        storage.down = false;

        UploadAccepted retried = service.upload(ALICE, Purpose.WALLPAPER, png, "again");
        assertThat(retried.status()).isEqualTo("PROCESSING");
        assertThat(rows()).isEqualTo(1);
    }

    @Test
    void aRefusedFileDoesNotTakeTheKey() {
        MockMultipartFile text =
                new MockMultipartFile("file", "a.png", "image/png", "no".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.upload(ALICE, Purpose.WALLPAPER, text, "never-used"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("status", 415);
        assertThat(idempotency.holds(ALICE.toString(), "never-used")).isFalse();
    }

    @Test
    void theKeyOfOneUserIsNotTheKeyOfAnother() {
        UUID bob = UUID.fromString("00000000-0000-4000-8000-000000000002");
        byte[] png = ImageSnifferTest.png();

        UploadAccepted alices = service.upload(ALICE, Purpose.WALLPAPER, file(png), "same-key");
        UploadAccepted bobs = service.upload(bob, Purpose.WALLPAPER, file(png), "same-key");

        assertThat(bobs.assetId()).isNotEqualTo(alices.assetId());
        assertThat(rows()).isEqualTo(2);
    }

    @Test
    void anAcceptedUploadGetsAProcessingJob() {
        UploadAccepted accepted = service.upload(ALICE, Purpose.WALLPAPER, file(ImageSnifferTest.png()), null);

        assertThat(queue.enqueued).containsExactly(accepted.assetId());
    }

    @Test
    void aReplayedUploadQueuesNothingAgain() {
        byte[] png = ImageSnifferTest.png();
        service.upload(ALICE, Purpose.WALLPAPER, file(png), "replayed");

        service.upload(ALICE, Purpose.WALLPAPER, file(png), "replayed");

        assertThat(queue.enqueued).hasSize(1);
    }

    @Test
    void aQueueThatIsDownDoesNotFailTheUpload() {
        queue.down = true;

        UploadAccepted accepted = service.upload(ALICE, Purpose.WALLPAPER, file(ImageSnifferTest.png()), null);

        assertThat(accepted.status()).isEqualTo("PROCESSING");
        assertThat(row(accepted.assetId())).containsEntry("status", "PROCESSING");
        assertThat(queue.enqueued).isEmpty();
    }

    @Test
    void aRefusedFileQueuesNothing() {
        MockMultipartFile text =
                new MockMultipartFile("file", "a.png", "image/png", "no".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.upload(ALICE, Purpose.WALLPAPER, text, null))
                .isInstanceOf(AppException.class);
        assertThat(queue.enqueued).isEmpty();
    }

    @Test
    void anAcceptedUploadIsCountedByItsPurposeAndAReplayIsNot() {
        byte[] png = ImageSnifferTest.png();
        service.upload(ALICE, Purpose.WALLPAPER, file(png), "counted");

        service.upload(ALICE, Purpose.WALLPAPER, file(png), "counted");

        assertThat(recorded.longValues("uploads"))
                .containsExactly(Map.entry("purpose=WALLPAPER,status=accepted", 1L));
    }

    @Test
    void aRefusedFileIsCountedAsRejected() {
        MockMultipartFile text =
                new MockMultipartFile("file", "a.png", "image/png", "no".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.upload(ALICE, Purpose.AVATAR, text, null))
                .isInstanceOf(AppException.class);

        assertThat(recorded.longValues("uploads"))
                .containsExactly(Map.entry("purpose=AVATAR,status=rejected", 1L));
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
