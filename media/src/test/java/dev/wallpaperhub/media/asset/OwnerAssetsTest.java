package dev.wallpaperhub.media.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.wallpaperhub.media.storage.Bucket;
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The cleanup for a deleted user, on a real PostgreSQL and a storage in memory. */
@EnabledIf("dev.wallpaperhub.media.asset.PostgresSupport#dockerAvailable")
class OwnerAssetsTest {

    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final UUID BOB = UUID.fromString("00000000-0000-4000-8000-0000000000b2");
    private static final byte[] BYTES = {1, 2, 3};

    private JdbcClient jdbc;
    private FakeStorage storage;
    private OwnerAssets owned;

    @BeforeEach
    void setUp() {
        DataSource dataSource = PostgresSupport.dataSource();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("delete from media_variant").update();
        jdbc.sql("delete from media_asset").update();
        storage = new FakeStorage();
        owned = new OwnerAssets(new MediaRepository(jdbc, PostgresSupport.auditTrail(jdbc, dataSource)), storage);
    }

    private static String id(int n) {
        return "ast_" + String.format("%026d", n);
    }

    private static String original(int n) {
        return "wallpaper/2026/12/" + id(n) + "/original.png";
    }

    private static String variant(int n, String kind) {
        return "wallpaper/2026/12/" + id(n) + "/" + kind.toLowerCase(Locale.ROOT) + ".webp";
    }

    /** A READY asset with two variants, rows and objects. */
    private void asset(int n, UUID owner) {
        jdbc.sql("""
                        insert into media_asset (id, owner_id, purpose, status, original_key, content_type, size_bytes, sha256,
                                                 width, height, created_at, updated_at)
                        values (:id, :owner, 'WALLPAPER', 'READY', :key, 'image/png', 10, repeat('a', 64), 1920, 1080,
                                now(), now())
                        """)
                .param("id", id(n))
                .param("owner", owner)
                .param("key", original(n))
                .update();
        storage.put(Bucket.ORIGINALS, original(n), BYTES, "image/png", null);
        for (String kind : new String[] {"PREVIEW", "THUMBNAIL"}) {
            jdbc.sql("""
                            insert into media_variant (asset_id, kind, key, width, height, format, size_bytes)
                            values (:asset, :kind, :key, 320, 180, 'webp', 3)
                            """)
                    .param("asset", id(n))
                    .param("kind", kind)
                    .param("key", variant(n, kind))
                    .update();
            storage.put(Bucket.PUBLIC, variant(n, kind), BYTES, "image/webp", null);
        }
    }

    private int rowsOf(UUID owner) {
        return jdbc.sql("select count(*) from media_asset where owner_id = :owner")
                .param("owner", owner)
                .query(Integer.class)
                .single();
    }

    @Test
    void everythingOfTheUserIsRemovedAndNothingOfOthers() {
        asset(1, ALICE);
        asset(2, ALICE);
        asset(3, BOB);

        int removed = owned.removeAllOf(ALICE);

        assertThat(removed).isEqualTo(2);
        assertThat(rowsOf(ALICE)).isZero();
        assertThat(rowsOf(BOB)).isEqualTo(1);
        assertThat(storage.originals.keySet())
                .containsExactlyInAnyOrder(
                        "ORIGINALS/" + original(3),
                        "PUBLIC/" + variant(3, "PREVIEW"),
                        "PUBLIC/" + variant(3, "THUMBNAIL"));
        assertThat(jdbc.sql("select count(*) from media_variant")
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
    }

    @Test
    void moreAssetsThanOneBatchAreAllRemoved() {
        for (int n = 1; n <= 250; n++) {
            asset(n, ALICE);
        }

        assertThat(owned.removeAllOf(ALICE)).isEqualTo(250);

        assertThat(rowsOf(ALICE)).isZero();
        assertThat(storage.originals).isEmpty();
    }

    @Test
    void aUserWithoutAssetsIsNotAnError() {
        asset(1, BOB);

        assertThat(owned.removeAllOf(ALICE)).isZero();
        assertThat(rowsOf(BOB)).isEqualTo(1);
    }

    @Test
    void aStorageThatFailsLeavesTheRowsSoThatTheNextTryFindsThem() {
        asset(1, ALICE);
        asset(2, ALICE);
        storage.down = true;

        assertThatThrownBy(() -> owned.removeAllOf(ALICE)).isInstanceOf(RuntimeException.class);
        assertThat(rowsOf(ALICE)).isEqualTo(2);

        storage.down = false;
        assertThat(owned.removeAllOf(ALICE)).isEqualTo(2);
        assertThat(rowsOf(ALICE)).isZero();
        assertThat(storage.originals).isEmpty();
    }

    @Test
    void anAssetThatIsStillProcessingIsRemovedToo() {
        asset(1, ALICE);
        jdbc.sql("delete from media_variant").update();
        jdbc.sql("update media_asset set status = 'PROCESSING', width = null, height = null")
                .update();

        assertThat(owned.removeAllOf(ALICE)).isEqualTo(1);
        assertThat(rowsOf(ALICE)).isZero();
    }
}
