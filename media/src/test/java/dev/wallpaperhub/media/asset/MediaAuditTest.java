package dev.wallpaperhub.media.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The audit trail of {@code media_asset} (V2 of the contract) with the real trigger on a real PostgreSQL: what the trigger writes by
 * itself, and what the repository adds (the actor and the trace id of the caller) and must not leak into later writes.
 */
@EnabledIf("dev.wallpaperhub.media.asset.PostgresSupport#dockerAvailable")
class MediaAuditTest {

    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String ID = "ast_00000000000000000000000001";
    private static final String TRACE = "0af7651916cd43dd8448eb211c80319c";

    private record Row(String action, UUID actor, String trace, String before, String after) {}

    private JdbcClient jdbc;
    private MediaRepository repository;

    @BeforeEach
    void setUp() {
        DataSource dataSource = PostgresSupport.dataSource();
        jdbc = JdbcClient.create(dataSource);
        jdbc.sql("delete from media_variant").update();
        jdbc.sql("delete from media_asset").update();
        jdbc.sql("delete from audit_log").update();
        repository = new MediaRepository(jdbc, PostgresSupport.auditTrail(jdbc, dataSource));
    }

    @AfterEach
    void clearMdc() {
        MDC.remove("trace_id");
    }

    private void upload() {
        repository.insertProcessing(
                ID, ALICE, "WALLPAPER", "wallpaper/2026/12/" + ID + "/original.png", "image/png", 1000, null);
    }

    private List<Row> trail() {
        return jdbc.sql("""
                        select action, actor_id, trace_id, before::text, after::text
                        from audit_log where entity_id = :id order by id
                        """)
                .param("id", ID)
                .query((rs, n) -> new Row(
                        rs.getString("action"),
                        rs.getObject("actor_id", UUID.class),
                        rs.getString("trace_id"),
                        rs.getString("before"),
                        rs.getString("after")))
                .list();
    }

    @Test
    void anUploadIsAuditedWithItsOwnerAndTheTraceOfTheRequest() {
        MDC.put("trace_id", TRACE);

        upload();

        assertThat(trail()).singleElement().satisfies(row -> {
            assertThat(row.action()).isEqualTo("ASSET_CREATED");
            assertThat(row.actor()).isEqualTo(ALICE);
            assertThat(row.trace()).isEqualTo(TRACE);
            assertThat(row.before()).isNull();
            assertThat(row.after()).contains("\"status\": \"PROCESSING\"", "\"purpose\": \"WALLPAPER\"");
        });
    }

    @Test
    void theActorDoesNotLeakIntoTheNextWrite() {
        MDC.put("trace_id", TRACE);
        upload();
        MDC.remove("trace_id");

        // what the pipeline does: no actor, no trace
        jdbc.sql("""
                        update media_asset set status = 'READY', width = 1920, height = 1080, sha256 = repeat('a', 64),
                            updated_at = now(), version = version + 1 where id = :id
                        """)
                .param("id", ID)
                .update();

        assertThat(trail()).hasSize(2).last().satisfies(row -> {
            assertThat(row.action()).isEqualTo("ASSET_READY");
            assertThat(row.actor()).isNull();
            assertThat(row.trace()).isNull();
            assertThat(row.before()).contains("\"status\": \"PROCESSING\"").doesNotContain("original_key");
            assertThat(row.after()).contains("\"status\": \"READY\"", "\"width\": 1920");
        });
    }

    @Test
    void aWriteThatOnlyTouchesTheBookkeepingWritesNothing() {
        upload();

        jdbc.sql("update media_asset set updated_at = now(), version = version + 1 where id = :id")
                .param("id", ID)
                .update();

        assertThat(trail()).extracting(Row::action).containsExactly("ASSET_CREATED");
    }

    @Test
    void aRejectionIsNamedAsOne() {
        upload();

        jdbc.sql("update media_asset set status = 'REJECTED', reject_reason = 'TOO_SMALL' where id = :id")
                .param("id", ID)
                .update();

        assertThat(trail()).extracting(Row::action).containsExactly("ASSET_CREATED", "ASSET_REJECTED");
        assertThat(trail().get(1).after()).contains("TOO_SMALL");
    }

    @Test
    void aDeleteNamesTheCallerOrTheSystem() {
        upload();
        repository.delete(ID, ALICE);
        upload();
        repository.delete(ID, null);

        assertThat(trail())
                .extracting(Row::action, Row::actor)
                .containsExactly(
                        tuple("ASSET_CREATED", ALICE),
                        tuple("ASSET_DELETED", ALICE),
                        tuple("ASSET_CREATED", ALICE),
                        tuple("ASSET_DELETED", null));
        assertThat(trail().get(1).before()).contains(ID).doesNotContain("original_key");
    }

    @Test
    void aTraceIdOfTheWrongShapeIsIgnoredAndNeverFailsTheUpload() {
        MDC.put("trace_id", "not-a-trace-id");

        upload();

        assertThat(trail()).singleElement().satisfies(row -> {
            assertThat(row.actor()).isEqualTo(ALICE);
            assertThat(row.trace()).isNull();
        });
    }
}
