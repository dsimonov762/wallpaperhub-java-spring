package dev.wallpaperhub.media.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.media.asset.PostgresSupport;
import dev.wallpaperhub.media.storage.Bucket;
import dev.wallpaperhub.platform.lock.RedisLock;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The removal of objects that no row points to, on a real PostgreSQL and a storage in memory. */
@EnabledIf("dev.wallpaperhub.media.asset.PostgresSupport#dockerAvailable")
class OrphanObjectsJobTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final Instant OLD = NOW.minus(Duration.ofHours(3));
    private static final Instant YOUNG = NOW.minus(Duration.ofMinutes(10));
    private static final byte[] BYTES = {1, 2, 3};

    private JdbcClient jdbc;
    private MemoryStorage storage;
    private RedisLock lock;
    private OrphanObjectsJob job;

    @BeforeEach
    void setUp() {
        DataSource dataSource = PostgresSupport.dataSource();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("delete from media_variant").update();
        jdbc.sql("delete from media_asset").update();
        storage = new MemoryStorage();
        lock = mock(RedisLock.class);
        when(lock.acquire("orphan-assets", Duration.ofMinutes(10))).thenReturn("token");
        PipelineRepository repository =
                new PipelineRepository(jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        job = new OrphanObjectsJob(storage, repository, lock, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static String id(int n) {
        return "ast_" + String.format("%026d", n);
    }

    private static String original(int n) {
        return "wallpaper/2026/12/" + id(n) + "/original.png";
    }

    private static String variant(int n, String name) {
        return "wallpaper/2026/12/" + id(n) + "/" + name + ".webp";
    }

    private void asset(int n) {
        jdbc.sql("""
                        insert into media_asset (id, owner_id, purpose, status, original_key, content_type, size_bytes, sha256,
                                                 width, height, created_at, updated_at)
                        values (:id, :owner, 'WALLPAPER', 'READY', :key, 'image/png', 10, repeat('a', 64), 1920, 1080,
                                now(), now())
                        """)
                .param("id", id(n))
                .param("owner", UUID.fromString("00000000-0000-4000-8000-000000000001"))
                .param("key", original(n))
                .update();
    }

    private void variantRow(int n, String kind, String key) {
        jdbc.sql("""
                        insert into media_variant (asset_id, kind, key, width, height, format, size_bytes)
                        values (:asset, :kind, :key, 1280, 720, 'webp', 3)
                        """)
                .param("asset", id(n))
                .param("kind", kind)
                .param("key", key)
                .update();
    }

    private boolean exists(Bucket bucket, String key) {
        return storage.objects.containsKey(bucket + "/" + key);
    }

    @Test
    void anOldOriginalWithoutARowIsRemoved() {
        storage.putAged(Bucket.ORIGINALS, original(1), BYTES, OLD);

        OrphanObjectsJob.Cleanup cleanup = job.cleanUp();

        assertThat(cleanup).isEqualTo(new OrphanObjectsJob.Cleanup(1, 1));
        assertThat(exists(Bucket.ORIGINALS, original(1))).isFalse();
        verify(lock).release("orphan-assets", "token");
    }

    @Test
    void aYoungObjectIsLeftAloneBecauseItsRowMayNotBeCommittedYet() {
        storage.putAged(Bucket.ORIGINALS, original(1), BYTES, YOUNG);
        storage.putAged(Bucket.PUBLIC, variant(1, "preview"), BYTES, YOUNG);

        OrphanObjectsJob.Cleanup cleanup = job.cleanUp();

        assertThat(cleanup).isEqualTo(new OrphanObjectsJob.Cleanup(0, 0));
        assertThat(exists(Bucket.ORIGINALS, original(1))).isTrue();
        assertThat(exists(Bucket.PUBLIC, variant(1, "preview"))).isTrue();
    }

    @Test
    void anOriginalWithARowIsKept() {
        asset(1);
        storage.putAged(Bucket.ORIGINALS, original(1), BYTES, OLD);

        OrphanObjectsJob.Cleanup cleanup = job.cleanUp();

        assertThat(cleanup).isEqualTo(new OrphanObjectsJob.Cleanup(0, 0));
        assertThat(exists(Bucket.ORIGINALS, original(1))).isTrue();
    }

    @Test
    void aVariantIsKeptWithItsRowAndRemovedWithout() {
        asset(1);
        variantRow(1, "PREVIEW", variant(1, "preview"));
        storage.putAged(Bucket.PUBLIC, variant(1, "preview"), BYTES, OLD);
        // written by a job whose transaction never committed
        storage.putAged(Bucket.PUBLIC, variant(1, "thumbnail"), BYTES, OLD);

        OrphanObjectsJob.Cleanup cleanup = job.cleanUp();

        assertThat(cleanup).isEqualTo(new OrphanObjectsJob.Cleanup(1, 1));
        assertThat(exists(Bucket.PUBLIC, variant(1, "preview"))).isTrue();
        assertThat(exists(Bucket.PUBLIC, variant(1, "thumbnail"))).isFalse();
    }

    @Test
    void anOriginalIsNotJudgedByTheVariantRowsAndTheOtherWayRound() {
        // a row for the key in the other table does not protect an object of this bucket
        asset(1);
        storage.putAged(Bucket.PUBLIC, original(1), BYTES, OLD);

        OrphanObjectsJob.Cleanup cleanup = job.cleanUp();

        assertThat(cleanup).isEqualTo(new OrphanObjectsJob.Cleanup(1, 1));
        assertThat(exists(Bucket.PUBLIC, original(1))).isFalse();
    }

    @Test
    void aKeyOutsideTheLayoutOfTheServiceIsNeverTouched() {
        storage.putAged(Bucket.ORIGINALS, "backup/dump.tar", BYTES, OLD);
        storage.putAged(Bucket.ORIGINALS, "wallpaper/2026/12/not-an-asset/original.png", BYTES, OLD);
        storage.putAged(Bucket.PUBLIC, "readme.txt", BYTES, OLD);

        OrphanObjectsJob.Cleanup cleanup = job.cleanUp();

        assertThat(cleanup).isEqualTo(new OrphanObjectsJob.Cleanup(0, 0));
        assertThat(storage.objects).hasSize(3);
    }

    @Test
    void noMoreThanTheCapIsRemovedInOneRunAndTheRestWaitsForTheNextOne() {
        for (int n = 1; n <= 520; n++) {
            storage.putAged(Bucket.ORIGINALS, original(n), BYTES, OLD);
        }

        OrphanObjectsJob.Cleanup first = job.cleanUp();
        OrphanObjectsJob.Cleanup second = job.cleanUp();

        assertThat(first).isEqualTo(new OrphanObjectsJob.Cleanup(520, OrphanObjectsJob.MAX_DELETES));
        assertThat(second).isEqualTo(new OrphanObjectsJob.Cleanup(20, 20));
        assertThat(storage.objects).isEmpty();
    }

    @Test
    void theCapIsSharedByBothBuckets() {
        for (int n = 1; n <= 400; n++) {
            storage.putAged(Bucket.ORIGINALS, original(n), BYTES, OLD);
            storage.putAged(Bucket.PUBLIC, variant(n, "preview"), BYTES, OLD);
        }

        OrphanObjectsJob.Cleanup cleanup = job.cleanUp();

        assertThat(cleanup).isEqualTo(new OrphanObjectsJob.Cleanup(800, OrphanObjectsJob.MAX_DELETES));
        assertThat(storage.objects).hasSize(300);
    }

    @Test
    void nothingHappensWhenAnotherInstanceHoldsTheLock() {
        when(lock.acquire("orphan-assets", Duration.ofMinutes(10))).thenReturn(null);
        storage.putAged(Bucket.ORIGINALS, original(1), BYTES, OLD);

        OrphanObjectsJob.Cleanup cleanup = job.cleanUp();

        assertThat(cleanup).isEqualTo(new OrphanObjectsJob.Cleanup(0, 0));
        assertThat(exists(Bucket.ORIGINALS, original(1))).isTrue();
        verify(lock, never()).release("orphan-assets", "token");
    }

    @Test
    void aStorageThatIsDownIsNotAnErrorOfTheScheduleAndTheLockIsGivenBack() {
        storage.down = true;

        job.scheduled();

        verify(lock).release("orphan-assets", "token");
    }
}
