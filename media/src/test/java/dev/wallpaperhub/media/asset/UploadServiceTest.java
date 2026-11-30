package dev.wallpaperhub.media.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.wallpaperhub.platform.problem.AppException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;

/** The upload on a real PostgreSQL with the schema of contracts/db-schema and an object storage in memory. */
@EnabledIf("dev.wallpaperhub.media.asset.PostgresSupport#dockerAvailable")
class UploadServiceTest {

    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-29T10:00:00Z"), ZoneOffset.UTC);

    private JdbcClient jdbc;
    private FakeStorage storage;
    private UploadService service;

    @BeforeEach
    void setUp() {
        jdbc = JdbcClient.create(PostgresSupport.dataSource());
        jdbc.sql("delete from media_variant").update();
        jdbc.sql("delete from media_asset").update();
        storage = new FakeStorage();
        service = new UploadService(new MediaRepository(jdbc), storage, CLOCK);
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

        UploadAccepted accepted = service.upload(ALICE, Purpose.WALLPAPER, file(png));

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
        UploadAccepted accepted = service.upload(ALICE, Purpose.AVATAR, file(ImageSnifferTest.webp()));

        assertThat(row(accepted.assetId())).containsEntry("content_type", "image/webp");
    }

    @Test
    void aFileThatIsNotAnImageIsRefusedAndNothingIsKept() {
        MockMultipartFile text =
                new MockMultipartFile("file", "a.png", "image/png", "not an image".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.upload(ALICE, Purpose.WALLPAPER, text))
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

        assertThatThrownBy(() -> service.upload(ALICE, Purpose.AVATAR, file(avif)))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(415);
                    assertThat(e.args().get("allowed")).isEqualTo("image/jpeg, image/png, image/webp");
                });
        assertThat(service.upload(ALICE, Purpose.WALLPAPER, file(avif)).status())
                .isEqualTo("PROCESSING");
    }

    @Test
    void theLimitOfThePurposeIsEnforcedBeforeAnythingIsStored() {
        byte[] big = new byte[5_000_001];
        System.arraycopy(ImageSnifferTest.png(), 0, big, 0, 8);

        assertThatThrownBy(() -> service.upload(ALICE, Purpose.AVATAR, file(big)))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(413);
                    assertThat(e.code()).isEqualTo("media.file-too-large");
                    assertThat(e.args()).containsEntry("maxSize", 5);
                });
        // the same file is fine as a wallpaper (30 MB)
        assertThat(service.upload(ALICE, Purpose.WALLPAPER, file(big)).assetId())
                .startsWith("ast_");
        assertThat(storage.originals).hasSize(1);
    }

    @Test
    void aStorageThatCannotBeReachedIsA503AndNoRowIsWritten() {
        storage.down = true;

        assertThatThrownBy(() -> service.upload(ALICE, Purpose.WALLPAPER, file(ImageSnifferTest.png())))
                .isInstanceOfSatisfying(
                        AppException.class, e -> assertThat(e.status()).isEqualTo(503));
        assertThat(jdbc.sql("select count(*) from media_asset")
                        .query(Long.class)
                        .single())
                .isZero();
    }
}
