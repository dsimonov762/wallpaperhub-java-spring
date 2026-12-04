package dev.wallpaperhub.media.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import dev.wallpaperhub.media.asset.PostgresSupport;
import dev.wallpaperhub.media.metrics.MediaMetrics;
import dev.wallpaperhub.media.metrics.RecordedMetrics;
import dev.wallpaperhub.media.pipeline.ProcessingService.Result;
import dev.wallpaperhub.media.storage.Bucket;
import dev.wallpaperhub.platform.problem.AppException;
import io.opentelemetry.sdk.metrics.data.HistogramPointData;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntBinaryOperator;
import javax.imageio.ImageIO;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The pipeline on a real PostgreSQL with the schema of contracts/db-schema, with storage in memory and the JDK as image codec. */
@EnabledIf("dev.wallpaperhub.media.asset.PostgresSupport#dockerAvailable")
class ProcessingServiceTest {

    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final PipelineProperties PROPERTIES = new PipelineProperties(
            2, 3, Duration.ZERO, Duration.ofSeconds(60), 100_000_000L, Duration.ofMinutes(5), Duration.ofHours(1));

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private JdbcClient jdbc;
    private PipelineRepository repository;
    private MemoryStorage storage;
    private AtomicBoolean moderationAllows;
    private ProcessingService service;
    private RecordingEvents events;
    private RecordedMetrics recorded;

    @BeforeEach
    void setUp() {
        DataSource dataSource = PostgresSupport.dataSource();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("delete from media_variant").update();
        jdbc.sql("delete from media_asset").update();
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        repository = new PipelineRepository(jdbc, transaction);
        storage = new MemoryStorage();
        moderationAllows = new AtomicBoolean(true);
        events = new RecordingEvents(id -> jdbc.sql("select status from media_asset where id = :id")
                .param("id", id)
                .query(String.class)
                .single());
        recorded = new RecordedMetrics();
        service = serviceWith(PROPERTIES);
    }

    private ProcessingService serviceWith(PipelineProperties properties) {
        return new ProcessingService(
                repository,
                storage,
                new JavaImageCodec(),
                (asset, overview) -> moderationAllows.get(),
                properties,
                events,
                recorded.metrics());
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private static byte[] png(int width, int height, IntBinaryOperator colour) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, colour.applyAsInt(x, y));
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            ImageIO.write(image, "png", out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** Dark on the right, bright on the left: the perceptual hash is all ones. */
    private static byte[] brightLeft(int width, int height) {
        return png(width, height, (x, y) -> (255 - x * 255 / width) * 0x010101);
    }

    /** The same picture with one pixel changed: other bytes, same look. */
    private static byte[] brightLeftEdited(int width, int height) {
        return png(width, height, (x, y) -> x == 3 && y == 3 ? 0xff0000 : (255 - x * 255 / width) * 0x010101);
    }

    /** Bright at the top: nothing changes from left to right, so the hash is all zeros. */
    private static byte[] brightTop(int width, int height) {
        return png(width, height, (x, y) -> (255 - y * 255 / height) * 0x010101);
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A new asset that waits for processing, with its original in the storage. */
    private String upload(String purpose, byte[] data) {
        String id = "ast_" + String.format("%026d", SEQUENCE.incrementAndGet());
        String key = purpose.toLowerCase(Locale.ROOT) + "/2026/11/" + id + "/original.png";
        storage.put(Bucket.ORIGINALS, key, data, "image/png", null);
        insert(id, purpose, key, data.length, sha256(data));
        return id;
    }

    private void insert(String id, String purpose, String key, int size, String sha256) {
        jdbc.sql("""
                        insert into media_asset (id, owner_id, purpose, status, original_key, content_type, size_bytes, sha256)
                        values (:id, :owner, :purpose, 'PROCESSING', :key, 'image/png', :size, :sha)
                        """)
                .param("id", id)
                .param("owner", ALICE)
                .param("purpose", purpose)
                .param("key", key)
                .param("size", Long.valueOf(size))
                .param("sha", sha256)
                .update();
    }

    private Map<String, Object> row(String id) {
        return jdbc.sql("""
                        select status, width, height, blurhash, palette::text as palette, reject_reason,
                               phash::text as phash, version
                        from media_asset where id = :id
                        """).param("id", id).query().singleRow();
    }

    private List<Map<String, Object>> variants(String id) {
        return jdbc.sql("""
                        select kind, key, width, height, format, size_bytes
                        from media_variant where asset_id = :id order by id
                        """).param("id", id).query().listOfRows();
    }

    private String rejectionOf(String purpose, byte[] data) {
        String id = upload(purpose, data);
        assertThat(service.process(id)).isEqualTo(Result.REJECTED);
        assertThat(variants(id)).isEmpty();
        return (String) row(id).get("reject_reason");
    }

    // ------------------------------------------------------------------------------------------------ results

    @Test
    void aWallpaperBecomesReadyWithItsVariantsAndFacts() {
        byte[] data = brightLeft(1920, 1080);
        String id = upload("WALLPAPER", data);

        assertThat(service.process(id)).isEqualTo(Result.READY);

        Map<String, Object> row = row(id);
        assertThat(row)
                .containsEntry("status", "READY")
                .containsEntry("width", 1920)
                .containsEntry("height", 1080)
                .containsEntry("reject_reason", null)
                .containsEntry("version", 1L);
        assertThat((String) row.get("blurhash")).hasSize(28).startsWith("L");
        assertThat((String) row.get("phash")).isEqualTo("1".repeat(64));
        assertThat((String) row.get("palette")).startsWith("[\"#");
        String folder = "wallpaper/2026/11/" + id + "/";
        assertThat(variants(id))
                .extracting(v -> v.get("kind"), v -> v.get("key"), v -> v.get("width"), v -> v.get("height"))
                .containsExactly(
                        tuple("FULL", folder + "full.webp", 1920, 1080),
                        tuple("PREVIEW", folder + "preview.webp", 1280, 720),
                        tuple("THUMBNAIL", folder + "thumbnail.webp", 320, 180));
        assertThat(variants(id)).allSatisfy(v -> assertThat(v).containsEntry("format", "webp"));
    }

    @Test
    void theVariantsAreInThePublicBucketAsImmutableWebpAndTheOriginalStaysPrivate() {
        byte[] data = brightLeft(1920, 1080);
        String id = upload("WALLPAPER", data);

        service.process(id);

        String key = "wallpaper/2026/11/" + id + "/preview.webp";
        MemoryStorage.Stored preview = storage.objects.get("PUBLIC/" + key);
        assertThat(preview).isNotNull();
        assertThat(preview.contentType()).isEqualTo("image/webp");
        assertThat(preview.cacheControl()).isEqualTo("public, max-age=31536000, immutable");
        assertThat(variants(id).get(1).get("size_bytes")).isEqualTo((long) preview.data().length);
        assertThat(storage.objects).containsKey("ORIGINALS/wallpaper/2026/11/" + id + "/original.png");
        assertThat(storage.objects.keySet().stream().filter(k -> k.startsWith("ORIGINALS/")))
                .hasSize(1);
    }

    @Test
    void anAvatarGetsThreeSquaresAndABannerTwoStrips() {
        String avatar = upload("AVATAR", brightLeft(600, 400));
        String banner = upload("BANNER", brightLeft(2000, 700));

        assertThat(service.process(avatar)).isEqualTo(Result.READY);
        assertThat(service.process(banner)).isEqualTo(Result.READY);

        assertThat(variants(avatar))
                .extracting(v -> v.get("kind"), v -> v.get("width"), v -> v.get("height"))
                .containsExactly(
                        tuple("AVATAR_512", 512, 512), tuple("AVATAR_128", 128, 128), tuple("AVATAR_48", 48, 48));
        assertThat(variants(banner))
                .extracting(v -> v.get("kind"), v -> v.get("width"), v -> v.get("height"))
                .containsExactly(tuple("BANNER_1500", 1500, 500), tuple("BANNER_750", 750, 250));
        assertThat(variants(avatar).get(0).get("key")).isEqualTo("avatar/2026/11/" + avatar + "/avatar_512.webp");
    }

    @Test
    void theTimeSinceTheUploadIsRecordedForReadyAndForRejectedAssets() {
        assertThat(service.process(upload("WALLPAPER", brightLeft(1920, 1080)))).isEqualTo(Result.READY);
        assertThat(rejectionOf("AVATAR", brightLeft(100, 100))).isEqualTo("TOO_SMALL");

        Map<String, HistogramPointData> points = recorded.histogram("image_processing");
        assertThat(points.keySet()).containsExactlyInAnyOrder("result=ready", "result=rejected");
        assertThat(points.get("result=ready").getCount()).isEqualTo(1);
        assertThat(points.get("result=ready").getSum()).isNotNegative();
        assertThat(points.get("result=rejected").getCount()).isEqualTo(1);
    }

    @Test
    void anAssetThatIsGivenUpIsInTheHistogramOnce() {
        String id = upload("WALLPAPER", brightLeft(1920, 1080));

        assertThat(service.giveUp(id)).isTrue();
        assertThat(service.giveUp(id)).isFalse();

        Map<String, HistogramPointData> points = recorded.histogram("image_processing");
        assertThat(points.keySet()).containsExactly("result=gave_up");
        assertThat(points.get("result=gave_up").getCount()).isEqualTo(1);
        assertThat(points.get("result=gave_up").getSum()).isNotNegative();
    }

    // ------------------------------------------------------------------------------------------------ rejections

    @Test
    void aPictureBelowTheMinimumOfItsPurposeIsRejectedTooSmall() {
        assertThat(rejectionOf("WALLPAPER", brightLeft(1000, 1000))).isEqualTo("TOO_SMALL");
        assertThat(rejectionOf("WALLPAPER", brightLeft(1919, 1080))).isEqualTo("TOO_SMALL");
        assertThat(rejectionOf("AVATAR", brightLeft(100, 100))).isEqualTo("TOO_SMALL");
        assertThat(rejectionOf("BANNER", brightLeft(1000, 300))).isEqualTo("TOO_SMALL");
        assertThat(storage.objects.keySet().stream().filter(k -> k.startsWith("PUBLIC/")))
                .isEmpty();
    }

    @Test
    void theMinimumItselfIsAccepted() {
        assertThat(service.process(upload("AVATAR", brightLeft(128, 128)))).isEqualTo(Result.READY);
        assertThat(service.process(upload("BANNER", brightLeft(1200, 300)))).isEqualTo(Result.READY);
    }

    @Test
    void somethingThatIsNotAnImageIsRejectedUnsupportedFormat() {
        assertThat(rejectionOf("WALLPAPER", "not an image".getBytes(StandardCharsets.UTF_8)))
                .isEqualTo("UNSUPPORTED_FORMAT");
    }

    @Test
    void aPictureWithTooManyPixelsIsRejectedBeforeItIsDecodedFurther() {
        PipelineProperties small = new PipelineProperties(
                2, 3, Duration.ZERO, Duration.ofSeconds(60), 1_000_000L, Duration.ofMinutes(5), Duration.ofHours(1));
        String id = upload("WALLPAPER", brightLeft(1920, 1080));

        assertThat(serviceWith(small).process(id)).isEqualTo(Result.REJECTED);

        assertThat(row(id)).containsEntry("reject_reason", "TOO_LARGE_PIXELS");
    }

    @Test
    void theSameBytesAsAReadyWallpaperAreADuplicate() {
        byte[] data = brightLeft(1920, 1080);
        assertThat(service.process(upload("WALLPAPER", data))).isEqualTo(Result.READY);

        assertThat(rejectionOf("WALLPAPER", data)).isEqualTo("DUPLICATE");
    }

    @Test
    void aPictureThatLooksTheSameIsADuplicateEvenWithOtherBytes() {
        assertThat(service.process(upload("WALLPAPER", brightLeft(1920, 1080)))).isEqualTo(Result.READY);

        assertThat(rejectionOf("WALLPAPER", brightLeftEdited(1920, 1080))).isEqualTo("DUPLICATE");
    }

    @Test
    void aDifferentPictureIsNotADuplicate() {
        assertThat(service.process(upload("WALLPAPER", brightLeft(1920, 1080)))).isEqualTo(Result.READY);

        assertThat(service.process(upload("WALLPAPER", brightTop(1920, 1080)))).isEqualTo(Result.READY);
    }

    @Test
    void onlyWallpapersAreCheckedForDuplicates() {
        byte[] data = brightLeft(1920, 1080);
        assertThat(service.process(upload("WALLPAPER", data))).isEqualTo(Result.READY);

        assertThat(service.process(upload("AVATAR", data))).isEqualTo(Result.READY);
    }

    @Test
    void aRejectedWallpaperDoesNotMakeLaterOnesDuplicates() {
        byte[] small = brightLeft(1000, 1000);
        assertThat(rejectionOf("WALLPAPER", small)).isEqualTo("TOO_SMALL");

        assertThat(service.process(upload("WALLPAPER", brightLeft(1920, 1080)))).isEqualTo(Result.READY);
    }

    @Test
    void theModerationHookCanRefuse() {
        moderationAllows.set(false);

        assertThat(rejectionOf("WALLPAPER", brightLeft(1920, 1080))).isEqualTo("MODERATION");
    }

    @Test
    void anOriginalThatIsNotInTheStorageIsRejectedOther() {
        String id = "ast_" + String.format("%026d", SEQUENCE.incrementAndGet());
        insert(id, "WALLPAPER", "wallpaper/2026/11/" + id + "/original.png", 10, "a".repeat(64));

        assertThat(service.process(id)).isEqualTo(Result.REJECTED);

        assertThat(row(id)).containsEntry("reject_reason", "OTHER");
    }

    // ------------------------------------------------------------------------------------------------ failures and
    // no-ops

    @Test
    void aStorageThatFailsLeavesTheAssetProcessingSoTheJobCanBeTriedAgain() {
        String id = upload("WALLPAPER", brightLeft(1920, 1080));
        storage.failPuts = true;

        assertThatThrownBy(() -> service.process(id)).isInstanceOf(AppException.class);

        assertThat(row(id)).containsEntry("status", "PROCESSING");
        assertThat(variants(id)).isEmpty();

        storage.failPuts = false;
        assertThat(service.process(id)).isEqualTo(Result.READY);
        assertThat(variants(id)).hasSize(3);
    }

    @Test
    void anAssetThatIsGoneOrFinishedIsSkipped() {
        String id = upload("WALLPAPER", brightLeft(1920, 1080));
        service.process(id);

        assertThat(service.process(id)).isEqualTo(Result.SKIPPED);
        assertThat(service.process("ast_" + "0".repeat(26))).isEqualTo(Result.SKIPPED);
    }

    @Test
    void anAssetDeletedWhileItIsProcessedLeavesNoVariantsBehind() {
        String id = upload("WALLPAPER", brightLeft(1920, 1080));
        ProcessingService deleting = new ProcessingService(
                repository,
                storage,
                new JavaImageCodec(),
                (asset, overview) -> {
                    jdbc.sql("delete from media_asset where id = :id")
                            .param("id", asset.id())
                            .update();
                    return true;
                },
                PROPERTIES,
                new RecordingEvents(_ -> "unused"),
                new MediaMetrics());

        assertThat(deleting.process(id)).isEqualTo(Result.SKIPPED);

        assertThat(storage.objects.keySet().stream().filter(k -> k.startsWith("PUBLIC/")))
                .isEmpty();
    }

    @Test
    void aReadyAssetIsAnnouncedOnceAndAfterItsCommit() {
        String id = upload("WALLPAPER", brightLeft(1920, 1080));

        assertThat(service.process(id)).isEqualTo(Result.READY);

        assertThat(events.announced).containsExactly(id + ":READY");
    }

    @Test
    void aRejectedAssetIsAnnouncedOnceAndAfterItsCommit() {
        String id = upload("WALLPAPER", brightLeft(640, 360));

        assertThat(service.process(id)).isEqualTo(Result.REJECTED);

        assertThat(events.announced).containsExactly(id + ":REJECTED");
    }

    @Test
    void nothingIsAnnouncedForAnAssetThatIsSkippedOrWhoseStorageFailed() {
        assertThat(service.process("ast_" + "0".repeat(26))).isEqualTo(Result.SKIPPED);
        String id = upload("WALLPAPER", brightLeft(1920, 1080));
        storage.down = true;
        assertThatThrownBy(() -> service.process(id)).isInstanceOf(RuntimeException.class);

        assertThat(events.announced).isEmpty();
    }

    @Test
    void givingUpAnnouncesTheRejectionOnce() {
        String id = upload("WALLPAPER", brightLeft(1920, 1080));

        assertThat(service.giveUp(id)).isTrue();
        assertThat(service.giveUp(id)).isFalse();

        assertThat(events.announced).containsExactly(id + ":REJECTED");
    }

    @Test
    void givingUpRejectsAnAssetThatIsStillProcessingOnce() {
        String id = upload("WALLPAPER", brightLeft(1920, 1080));

        assertThat(service.giveUp(id)).isTrue();
        assertThat(service.giveUp(id)).isFalse();

        assertThat(row(id)).containsEntry("status", "REJECTED").containsEntry("reject_reason", "OTHER");
    }
}
