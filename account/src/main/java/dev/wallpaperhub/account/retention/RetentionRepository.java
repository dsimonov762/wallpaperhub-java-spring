package dev.wallpaperhub.account.retention;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The SQL of the daily jobs. The indexes are those of the schema: {@code users_deleted_idx} and {@code outbox_published_idx}. */
@Repository
class RetentionRepository {

    private final JdbcClient jdbc;

    RetentionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The PostgreSQL driver takes an {@code OffsetDateTime} for a {@code timestamptz}, not an {@code Instant}. */
    private static OffsetDateTime at(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    /** Users that were soft-deleted before the cutoff, oldest first. */
    List<UUID> deletedBefore(Instant cutoff, int limit) {
        return jdbc.sql("""
                        select id from users
                        where deleted_at is not null and deleted_at < :cutoff
                        order by deleted_at, id
                        limit :limit
                        """)
                .param("cutoff", at(cutoff))
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }

    /** Removes the row, but only if it is still a user that was deleted before the cutoff. */
    boolean deleteUser(UUID id, Instant cutoff) {
        int rows = jdbc.sql("""
                        delete from users
                        where id = :id and deleted_at is not null and deleted_at < :cutoff
                        """)
                .param("id", id)
                .param("cutoff", at(cutoff))
                .update();
        return rows > 0;
    }

    /**
     * The audit rows of a purged user keep their place in the trail (who did what, when) but lose the profile fields in {@code before} and
     * {@code after}: those are personal data that the purge is meant to remove.
     */
    int scrubAudit(UUID id) {
        return jdbc.sql("""
                        update audit_log set before = null, after = null
                        where entity_type = 'user' and entity_id = :id and (before is not null or after is not null)
                        """)
                .param("id", id.toString())
                .update();
    }

    /** Removes up to {@code limit} published outbox rows from before the cutoff and says how many were removed. */
    int deletePublishedBefore(Instant cutoff, int limit) {
        return jdbc.sql("""
                        delete from outbox_event
                        where id in (
                            select id from outbox_event
                            where published_at is not null and published_at < :cutoff
                            order by published_at
                            limit :limit
                        )
                        """)
                .param("cutoff", at(cutoff))
                .param("limit", limit)
                .update();
    }
}
