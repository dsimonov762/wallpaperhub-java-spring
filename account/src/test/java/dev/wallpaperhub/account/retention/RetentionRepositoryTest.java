package dev.wallpaperhub.account.retention;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.account.audit.AuditWriter;
import dev.wallpaperhub.account.user.PostgresSupport;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The SQL of the daily jobs and the removal of one user on a real PostgreSQL with the schema of contracts/db-schema. No web layer and no
 * security: only the beans of the retention package, the audit writer and what Spring Boot configures for the database.
 */
@SpringBootTest(
        classes = RetentionRepositoryTest.TestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "spring.jpa.hibernate.ddl-auto=validate",
            "spring.application.name=account-test",
            "spring.grpc.server.port=0",
            "spring.data.redis.host=localhost",
            "spring.data.redis.port=6379"
        })
@EnabledIf("dev.wallpaperhub.account.user.PostgresSupport#dockerAvailable")
class RetentionRepositoryTest {

    private static final UUID OLD_DELETED = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID RECENT_DELETED = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID ACTIVE = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID OLDER_DELETED = UUID.fromString("00000000-0000-4000-8000-000000000004");

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import({RetentionRepository.class, UserPurger.class, AuditWriter.class})
    static class TestConfig {}

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @Autowired
    private RetentionRepository repository;

    @Autowired
    private UserPurger purger;

    @Autowired
    private JdbcClient jdbc;

    private Instant cutoff;

    @BeforeEach
    void seed() {
        clean();
        cutoff = Instant.now().minus(Duration.ofDays(30));
        insertUser(OLD_DELETED, "old_deleted", true, 40);
        insertUser(OLDER_DELETED, "older_deleted", true, 90);
        insertUser(RECENT_DELETED, "recent_deleted", true, 5);
        insertUser(ACTIVE, "active_user", false, 0);
    }

    @AfterEach
    void clean() {
        jdbc.sql("delete from outbox_event").update();
        jdbc.sql("delete from audit_log").update();
        jdbc.sql("delete from users").update();
    }

    private void insertUser(UUID id, String username, boolean deleted, int daysAgo) {
        jdbc.sql("""
                        insert into users (id, username, email, display_name, deleted_at)
                        values (:id, :username, :email, :username,
                                case when :deleted then now() - make_interval(days => :days) end)
                        """)
                .param("id", id)
                .param("username", username)
                .param("email", username + "@example.com")
                .param("deleted", deleted)
                .param("days", daysAgo)
                .update();
    }

    private void insertOutbox(boolean published, int daysAgo) {
        jdbc.sql("""
                        insert into outbox_event (event_id, aggregate_type, aggregate_id, event_type, topic, payload, published_at)
                        values (:eventId, 'user', 'a', 'UserDeleted', 'account.user.deleted.v1', '{}'::jsonb,
                                case when :published then now() - make_interval(days => :days) end)
                        """)
                .param("eventId", UUID.randomUUID())
                .param("published", published)
                .param("days", daysAgo)
                .update();
    }

    private void insertAudit(UUID user, String action) {
        jdbc.sql("""
                        insert into audit_log (actor_id, action, entity_type, entity_id, before, after)
                        values (:actor, :action, 'user', :id, '{"bio":"old"}'::jsonb, '{"bio":"new"}'::jsonb)
                        """)
                .param("actor", user)
                .param("action", action)
                .param("id", user.toString())
                .update();
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    @Test
    void deletedBeforeFindsOnlyUsersDeletedLongEnoughAgoOldestFirst() {
        List<UUID> found = repository.deletedBefore(cutoff, 10);

        assertThat(found).containsExactly(OLDER_DELETED, OLD_DELETED);
    }

    @Test
    void deletedBeforeHonoursTheLimit() {
        List<UUID> found = repository.deletedBefore(cutoff, 1);

        assertThat(found).containsExactly(OLDER_DELETED);
    }

    @Test
    void deleteUserRemovesOnlyADeletedUserOfTheRightAge() {
        assertThat(repository.deleteUser(ACTIVE, cutoff)).isFalse();
        assertThat(repository.deleteUser(RECENT_DELETED, cutoff)).isFalse();
        assertThat(repository.deleteUser(OLD_DELETED, cutoff)).isTrue();
        assertThat(repository.deleteUser(OLD_DELETED, cutoff)).isFalse();

        assertThat(count("select count(*) from users")).isEqualTo(3);
    }

    @Test
    void scrubAuditKeepsTheRowsButNotTheProfileFields() {
        insertAudit(OLD_DELETED, "PROFILE_UPDATED");
        insertAudit(ACTIVE, "PROFILE_UPDATED");

        int scrubbed = repository.scrubAudit(OLD_DELETED);

        assertThat(scrubbed).isEqualTo(1);
        assertThat(count("select count(*) from audit_log")).isEqualTo(2);
        String empty = "select count(*) from audit_log where before is null and after is null";
        assertThat(count(empty)).isEqualTo(1);
    }

    @Test
    void deletePublishedBeforeRemovesOnlyOldPublishedRowsAndOnlyAsManyAsAsked() {
        insertOutbox(true, 10);
        insertOutbox(true, 9);
        insertOutbox(true, 8);
        insertOutbox(true, 1);
        insertOutbox(false, 30);
        Instant weekAgo = Instant.now().minus(Duration.ofDays(7));

        assertThat(repository.deletePublishedBefore(weekAgo, 2)).isEqualTo(2);
        assertThat(repository.deletePublishedBefore(weekAgo, 2)).isEqualTo(1);
        assertThat(repository.deletePublishedBefore(weekAgo, 2)).isZero();

        String all = "select count(*) from outbox_event";
        String waiting = "select count(*) from outbox_event where published_at is null";
        assertThat(count(all)).isEqualTo(2);
        assertThat(count(waiting)).isEqualTo(1);
    }

    @Test
    void purgingAUserRemovesTheRowScrubsTheAuditAndWritesAnAuditRowWithoutActor() {
        insertAudit(OLD_DELETED, "PROFILE_UPDATED");

        boolean purged = purger.purge(OLD_DELETED, cutoff);

        assertThat(purged).isTrue();
        String scrubbed = "select count(*) from audit_log where entity_id = '" + OLD_DELETED + "' and before is null";
        String system = "select count(*) from audit_log where action = 'USER_PURGED' and actor_id is null";
        String gone = "select count(*) from users where username = 'old_deleted'";
        assertThat(count(gone)).isZero();
        assertThat(count(scrubbed)).isEqualTo(2);
        assertThat(count(system)).isEqualTo(1);
    }

    @Test
    void purgingAUserThatIsNotDueChangesNothing() {
        boolean purged = purger.purge(RECENT_DELETED, cutoff);

        assertThat(purged).isFalse();
        assertThat(count("select count(*) from users")).isEqualTo(4);
        assertThat(count("select count(*) from audit_log")).isZero();
    }
}
