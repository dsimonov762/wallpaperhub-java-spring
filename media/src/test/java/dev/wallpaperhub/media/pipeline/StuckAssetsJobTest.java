package dev.wallpaperhub.media.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.media.asset.PostgresSupport;
import dev.wallpaperhub.platform.lock.RedisLock;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The safety net on a real PostgreSQL: which assets get a new job and which are given up. */
@EnabledIf("dev.wallpaperhub.media.asset.PostgresSupport#dockerAvailable")
class StuckAssetsJobTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private static final PipelineProperties PROPERTIES = new PipelineProperties(
            2, 3, Duration.ZERO, Duration.ofSeconds(60), 100_000_000L, Duration.ofMinutes(5), Duration.ofHours(1));

    private JdbcClient jdbc;
    private JobQueue queue;
    private RedisLock lock;
    private StuckAssetsJob job;
    private RecordingEvents events;

    @BeforeEach
    void setUp() {
        DataSource dataSource = PostgresSupport.dataSource();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("delete from media_variant").update();
        jdbc.sql("delete from media_asset").update();
        queue = mock(JobQueue.class);
        lock = mock(RedisLock.class);
        when(lock.acquire("orphan-assets", Duration.ofMinutes(2))).thenReturn("token");
        PipelineRepository repository =
                new PipelineRepository(jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        events = new RecordingEvents(id -> jdbc.sql("select status from media_asset where id = :id")
                .param("id", id)
                .query(String.class)
                .single());
        job = new StuckAssetsJob(repository, queue, lock, PROPERTIES, Clock.fixed(NOW, ZoneOffset.UTC), events);
    }

    private static String id(int n) {
        return "ast_" + String.format("%026d", n);
    }

    private void asset(int n, String status, Duration age) {
        jdbc.sql("""
                        insert into media_asset (id, owner_id, purpose, status, original_key, content_type, size_bytes, sha256,
                                                 width, height, reject_reason, created_at, updated_at)
                        values (:id, :owner, 'WALLPAPER', :status, :key, 'image/png', 10, repeat('a', 64),
                                case when :status = 'READY' then 1920 end, case when :status = 'READY' then 1080 end,
                                case when :status = 'REJECTED' then 'OTHER' end, :at, :at)
                        """)
                .param("id", id(n))
                .param("owner", UUID.fromString("00000000-0000-4000-8000-000000000001"))
                .param("status", status)
                .param("key", "wallpaper/2026/12/" + id(n) + "/original.png")
                .param("at", Timestamp.from(NOW.minus(age)))
                .update();
    }

    private String status(int n) {
        Map<String, Object> row = jdbc.sql("select status from media_asset where id = :id")
                .param("id", id(n))
                .query()
                .singleRow();
        return (String) row.get("status");
    }

    @Test
    void anAssetThatWaitsTooLongGetsANewJobAndAFreshOneDoesNot() {
        asset(1, "PROCESSING", Duration.ofMinutes(10));
        asset(2, "PROCESSING", Duration.ofMinutes(1));

        StuckAssetsJob.Sweep sweep = job.sweep();

        assertThat(sweep).isEqualTo(new StuckAssetsJob.Sweep(1, 0));
        verify(queue).enqueue(id(1));
        verify(queue, never()).enqueue(id(2));
        assertThat(status(1)).isEqualTo("PROCESSING");
    }

    @Test
    void anAssetThatNeverLeftProcessingIsGivenUp() {
        asset(1, "PROCESSING", Duration.ofHours(2));

        StuckAssetsJob.Sweep sweep = job.sweep();

        assertThat(sweep).isEqualTo(new StuckAssetsJob.Sweep(0, 1));
        verify(queue, never()).enqueue(any());
        assertThat(status(1)).isEqualTo("REJECTED");
        assertThat(events.announced).containsExactly(id(1) + ":REJECTED");
    }

    @Test
    void finishedAssetsAreLeftAlone() {
        asset(1, "READY", Duration.ofHours(5));
        asset(2, "REJECTED", Duration.ofHours(5));

        assertThat(job.sweep()).isEqualTo(new StuckAssetsJob.Sweep(0, 0));

        assertThat(status(1)).isEqualTo("READY");
        assertThat(status(2)).isEqualTo("REJECTED");
    }

    @Test
    void whoeverDoesNotHoldTheLockDoesNothing() {
        asset(1, "PROCESSING", Duration.ofHours(2));
        when(lock.acquire("orphan-assets", Duration.ofMinutes(2))).thenReturn(null);

        assertThat(job.sweep()).isEqualTo(new StuckAssetsJob.Sweep(0, 0));

        assertThat(status(1)).isEqualTo("PROCESSING");
        verify(lock, never()).release(any(), any());
    }

    @Test
    void theLockIsReleasedAfterTheRun() {
        job.sweep();

        verify(lock).release("orphan-assets", "token");
    }

    @Test
    void aSweepThatFailsIsLoggedAndTheLockIsStillReleased() {
        asset(1, "PROCESSING", Duration.ofMinutes(10));
        doThrow(new IllegalStateException("redis")).when(queue).enqueue(any());

        job.scheduled();

        verify(lock).release("orphan-assets", "token");
    }
}
