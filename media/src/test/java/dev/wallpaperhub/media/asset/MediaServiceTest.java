package dev.wallpaperhub.media.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;

import dev.wallpaperhub.media.MediaProperties;
import dev.wallpaperhub.media.storage.PresignedUrl;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/** The read side on a real PostgreSQL with the schema of contracts/db-schema (the tests insert rows, they never define tables). */
@EnabledIf("dev.wallpaperhub.media.asset.PostgresSupport#dockerAvailable")
class MediaServiceTest {

    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID BOB = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final String BASE = "http://localhost:9000/wallpaperhub-media";

    private JdbcClient jdbc;
    private FakeStorage storage;
    private MediaService service;

    @BeforeEach
    void setUp() {
        DataSource dataSource = PostgresSupport.dataSource();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("delete from media_variant").update();
        jdbc.sql("delete from media_asset").update();
        storage = new FakeStorage();
        service = new MediaService(
                new MediaRepository(jdbc, PostgresSupport.auditTrail(jdbc, dataSource)),
                new MediaProperties(BASE),
                JsonMapper.builder().build(),
                storage);
    }

    /** A valid asset id: {@code ast_} and 26 characters of the ULID alphabet. */
    private static String id(int n) {
        return "ast_" + String.format("%026d", n);
    }

    private void ready(int n, UUID owner, String purpose, String createdAt) {
        jdbc.sql("""
                        insert into media_asset (id, owner_id, purpose, status, original_key, content_type, size_bytes,
                                                 width, height, sha256, blurhash, palette, created_at, updated_at, version)
                        values (:id, :owner, :purpose, 'READY', :key, 'image/png', 1000, 512, 512, repeat('a', 64),
                                'LMIh[Q~9M_xr', '["#90a141","#b5b052"]'::jsonb, :at, :at, 3)
                        """)
                .param("id", id(n))
                .param("owner", owner)
                .param("purpose", purpose)
                .param("key", "original/" + n)
                .param("at", Timestamp.from(Instant.parse(createdAt)))
                .update();
    }

    private void variant(int n, String kind, String key) {
        jdbc.sql("""
                        insert into media_variant (asset_id, kind, key, width, height, format, size_bytes)
                        values (:asset, :kind, :key, 512, 512, 'webp', 3068)
                        """)
                .param("asset", id(n))
                .param("kind", kind)
                .param("key", key)
                .update();
    }

    private void processing(int n, UUID owner) {
        jdbc.sql("""
                        insert into media_asset (id, owner_id, purpose, status, original_key, content_type, size_bytes)
                        values (:id, :owner, 'WALLPAPER', 'PROCESSING', :key, 'image/jpeg', 2000)
                        """)
                .param("id", id(n))
                .param("owner", owner)
                .param("key", "original/" + n)
                .update();
    }

    @Test
    void theOwnerGetsTheAssetWithItsPublicVariants() {
        ready(1, ALICE, "AVATAR", "2026-07-01T10:00:00Z");
        variant(1, "AVATAR_512", "avatar/2026/07/" + id(1) + "/avatar_512.webp");
        variant(1, "AVATAR_128", "avatar/2026/07/" + id(1) + "/avatar_128.webp");

        AssetView view = service.get(id(1), ALICE.toString(), false);

        assertThat(view.version()).isEqualTo(3);
        MediaAssetResponse asset = view.asset();
        assertThat(asset.id()).isEqualTo(id(1));
        assertThat(asset.ownerId()).isEqualTo(ALICE);
        assertThat(asset.status()).isEqualTo("READY");
        assertThat(asset.palette()).containsExactly("#90a141", "#b5b052");
        assertThat(asset.blurhash()).isEqualTo("LMIh[Q~9M_xr");
        assertThat(asset.rejectReason()).isNull();
        assertThat(asset.createdAt()).isEqualTo(Instant.parse("2026-07-01T10:00:00Z"));
        assertThat(asset.variants())
                .extracting(MediaVariantResponse::kind, MediaVariantResponse::url)
                .containsExactly(
                        tuple("AVATAR_512", BASE + "/avatar/2026/07/" + id(1) + "/avatar_512.webp"),
                        tuple("AVATAR_128", BASE + "/avatar/2026/07/" + id(1) + "/avatar_128.webp"));
    }

    @Test
    void anotherUserIsRefusedButAnInternalCallerIsNot() {
        ready(1, ALICE, "AVATAR", "2026-07-01T10:00:00Z");

        assertThatThrownBy(() -> service.get(id(1), BOB.toString(), false))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(403);
                    assertThat(e.code()).isEqualTo("media.asset-not-owned");
                });
        assertThat(service.get(id(1), BOB.toString(), true).asset().ownerId()).isEqualTo(ALICE);
    }

    @Test
    void anAssetThatIsStillProcessingHasNoDimensionsAndNoVariants() {
        processing(2, ALICE);

        MediaAssetResponse asset = service.get(id(2), ALICE.toString(), false).asset();

        assertThat(asset.status()).isEqualTo("PROCESSING");
        assertThat(asset.width()).isNull();
        assertThat(asset.blurhash()).isNull();
        assertThat(asset.palette()).isEmpty();
        assertThat(asset.variants()).isEmpty();
    }

    @Test
    void anUnknownIdAndAnIdThatCannotBeOneAreNotFound() {
        for (String id : new String[] {id(99), "ast_short", "wp_01HXZ3Q8K5N2V7B9C4D6F8G0JM", "../etc"}) {
            assertThatThrownBy(() -> service.get(id, ALICE.toString(), false))
                    .isInstanceOfSatisfying(AppException.class, e -> {
                        assertThat(e.status()).isEqualTo(404);
                        assertThat(e.code()).isEqualTo("media.asset-not-found");
                    });
        }
    }

    @Test
    void theListIsTheCallersOwnNewestFirstAndFiltered() {
        ready(1, ALICE, "AVATAR", "2026-07-01T10:00:00Z");
        ready(2, ALICE, "BANNER", "2026-07-02T10:00:00Z");
        processing(3, ALICE);
        ready(4, BOB, "AVATAR", "2026-07-03T10:00:00Z");
        variant(1, "AVATAR_48", "avatar/48/" + id(1));

        MediaPageResponse all = service.list(ALICE, null, null, true, 0, 20);

        assertThat(all.totalItems()).isEqualTo(3);
        assertThat(all.totalPages()).isEqualTo(1);
        // the asset that is PROCESSING has the newest created_at (now())
        assertThat(all.items()).extracting(MediaAssetResponse::id).containsExactly(id(3), id(2), id(1));
        assertThat(all.items().get(2).variants()).hasSize(1);
        assertThat(service.list(ALICE, null, null, false, 0, 20).items())
                .extracting(MediaAssetResponse::id)
                .containsExactly(id(1), id(2), id(3));
        assertThat(service.list(ALICE, "AVATAR", null, true, 0, 20).items())
                .extracting(MediaAssetResponse::id)
                .containsExactly(id(1));
        assertThat(service.list(ALICE, null, "PROCESSING", true, 0, 20).items())
                .extracting(MediaAssetResponse::id)
                .containsExactly(id(3));
        assertThat(service.list(ALICE, "BANNER", "PROCESSING", true, 0, 20).items())
                .isEmpty();
    }

    @Test
    void pagesAreCountedOverTheWholeResult() {
        for (int n = 1; n <= 5; n++) {
            ready(n, ALICE, "WALLPAPER", "2026-07-0" + n + "T10:00:00Z");
        }

        MediaPageResponse second = service.list(ALICE, null, null, true, 1, 2);

        assertThat(second.page()).isEqualTo(1);
        assertThat(second.size()).isEqualTo(2);
        assertThat(second.totalItems()).isEqualTo(5);
        assertThat(second.totalPages()).isEqualTo(3);
        assertThat(second.items()).extracting(MediaAssetResponse::id).containsExactly(id(3), id(2));
        assertThat(service.list(ALICE, null, null, true, 5, 2).items()).isEmpty();
        assertThat(service.list(BOB, null, null, true, 0, 20).totalPages()).isZero();
    }

    @Test
    void theOwnerGetsAPresignedUrlForTheOriginalInThePrivateBucket() {
        ready(1, ALICE, "WALLPAPER", "2026-07-01T10:00:00Z");

        PresignedUrl url = service.presign(id(1), ALICE.toString(), "ORIGINAL", Duration.ofMinutes(5));

        assertThat(url.url()).isEqualTo("http://storage.test/originals/original/1");
        assertThat(url.expiresAt()).isEqualTo(Instant.parse("2026-11-30T10:05:00Z"));
    }

    @Test
    void aVariantIsPresignedInThePublicBucketAndAnUnknownOneNamesTheChoices() {
        ready(1, ALICE, "AVATAR", "2026-07-01T10:00:00Z");
        variant(1, "AVATAR_512", "avatar/512/" + id(1));
        String owner = ALICE.toString();

        PresignedUrl url = service.presign(id(1), owner, "AVATAR_512", Duration.ofSeconds(60));

        assertThat(url.url()).isEqualTo("http://storage.test/public/avatar/512/" + id(1));
        Throwable thrown = catchThrowable(() -> service.presign(id(1), owner, "WIDE", Duration.ofSeconds(60)));
        assertThat(thrown).isInstanceOf(ValidationFailedException.class);
        List<Issue> issues = ((ValidationFailedException) thrown).issues();
        assertThat(issues).hasSize(1);
        assertThat(issues.get(0).field()).isEqualTo("variant");
        assertThat(issues.get(0).code()).isEqualTo("OneOf");
        assertThat(issues.get(0).args()).containsEntry("allowed", "ORIGINAL, AVATAR_512");
    }

    @Test
    void presignAndDeleteAreForTheOwnerOnlyAndNeedAnAssetThatExists() {
        ready(1, ALICE, "AVATAR", "2026-07-01T10:00:00Z");
        String bob = BOB.toString();
        String alice = ALICE.toString();
        Duration validity = Duration.ofSeconds(60);

        int presignOfOther = statusOf(catchThrowable(() -> service.presign(id(1), bob, "ORIGINAL", validity)));
        int deleteOfOther = statusOf(catchThrowable(() -> service.delete(id(1), bob)));
        int deleteOfUnknown = statusOf(catchThrowable(() -> service.delete(id(99), alice)));
        int presignOfBadId = statusOf(catchThrowable(() -> service.presign("nope", alice, "ORIGINAL", validity)));

        assertThat(presignOfOther).isEqualTo(403);
        assertThat(deleteOfOther).isEqualTo(403);
        assertThat(deleteOfUnknown).isEqualTo(404);
        assertThat(presignOfBadId).isEqualTo(404);
        assertThat(count()).isEqualTo(1);
    }

    private void stored(String key) {
        storage.originals.put(key, new FakeStorage.Stored(new byte[] {1}, "image/png"));
    }

    private static int statusOf(Throwable thrown) {
        assertThat(thrown).isInstanceOf(AppException.class);
        return ((AppException) thrown).status();
    }

    @Test
    void deletingRemovesTheObjectsAndTheRowWithItsVariants() {
        ready(1, ALICE, "AVATAR", "2026-07-01T10:00:00Z");
        ready(2, ALICE, "AVATAR", "2026-07-02T10:00:00Z");
        variant(1, "AVATAR_512", "avatar/512/" + id(1));
        variant(1, "AVATAR_128", "avatar/128/" + id(1));
        stored("ORIGINALS/original/1");
        stored("PUBLIC/avatar/512/" + id(1));
        stored("PUBLIC/avatar/128/" + id(1));
        stored("ORIGINALS/original/2");

        service.delete(id(1), ALICE.toString());

        assertThat(storage.originals).containsOnlyKeys("ORIGINALS/original/2");
        assertThat(count()).isEqualTo(1);
        long variants =
                jdbc.sql("select count(*) from media_variant").query(Long.class).single();
        assertThat(variants).isZero();
    }

    @Test
    void aStorageThatFailsLeavesTheAssetSoTheSameRequestCanBeRepeated() {
        ready(1, ALICE, "AVATAR", "2026-07-01T10:00:00Z");
        storage.down = true;

        int status = statusOf(catchThrowable(() -> service.delete(id(1), ALICE.toString())));
        assertThat(status).isEqualTo(503);
        assertThat(count()).isEqualTo(1);

        storage.down = false;
        service.delete(id(1), ALICE.toString());
        assertThat(count()).isZero();
    }

    private long count() {
        return jdbc.sql("select count(*) from media_asset").query(Long.class).single();
    }
}
