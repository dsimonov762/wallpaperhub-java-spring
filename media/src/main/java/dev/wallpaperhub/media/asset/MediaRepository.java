package dev.wallpaperhub.media.asset;

import dev.wallpaperhub.media.audit.AuditTrail;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Reads of {@code media_asset} and {@code media_variant} (contracts/db-schema/postgres/media/V1__init.sql). Plain SQL: see the media POM. */
@Repository
class MediaRepository {

    /** One page of assets and the number of assets over all pages. */
    record Slice(List<AssetRow> items, long total) {}

    private static final String COLUMNS = """
            id, owner_id, purpose, status, original_key, content_type, size_bytes, width, height, blurhash,
            palette::text as palette, reject_reason, created_at, updated_at, version
            """;

    // The filters are optional: a null parameter matches everything. The cast tells PostgreSQL the type of a null.
    private static final String OWNED = """
            from media_asset
            where owner_id = :owner
              and (cast(:purpose as text) is null or purpose = :purpose)
              and (cast(:status as text) is null or status = :status)
            """;

    private final JdbcClient jdbc;
    private final AuditTrail audit;

    MediaRepository(JdbcClient jdbc, AuditTrail audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    /**
     * A new upload: the original is stored, nothing is known about the image yet (the pipeline fills in the rest). The audit row names
     * the owner as the actor.
     */
    void insertProcessing(
            String id,
            UUID owner,
            String purpose,
            String originalKey,
            String contentType,
            long sizeBytes,
            String sha256) {
        audit.run(owner, () -> insert(id, owner, purpose, originalKey, contentType, sizeBytes, sha256));
    }

    private void insert(
            String id,
            UUID owner,
            String purpose,
            String originalKey,
            String contentType,
            long sizeBytes,
            String sha256) {
        jdbc.sql("""
                        insert into media_asset (id, owner_id, purpose, status, original_key, content_type, size_bytes, sha256)
                        values (:id, :owner, :purpose, 'PROCESSING', :key, :contentType, :size, :sha256)
                        """)
                .param("id", id)
                .param("owner", owner)
                .param("purpose", purpose)
                .param("key", originalKey)
                .param("contentType", contentType)
                .param("size", Long.valueOf(sizeBytes))
                .param("sha256", sha256)
                .update();
    }

    /** The id and the key of the original of some of the assets of an owner (the next ones, whatever was done to the earlier ones). */
    List<AssetKeys> keysOf(UUID owner, int limit) {
        return jdbc.sql("select id, original_key from media_asset where owner_id = :owner order by id limit :limit")
                .param("owner", owner)
                .param("limit", Integer.valueOf(limit))
                .query((rs, row) -> new AssetKeys(rs.getString("id"), rs.getString("original_key")))
                .list();
    }

    /** What is needed to remove an asset from the storage. */
    record AssetKeys(String id, String originalKey) {}

    /**
     * The row; its variants go with it ({@code on delete cascade} of media_variant). {@code actor} is the person who asked for it, or
     * null for a removal that nobody asked for (the user was deleted): the audit row then says "system".
     */
    void delete(String id, UUID actor) {
        audit.run(
                actor,
                () -> jdbc.sql("delete from media_asset where id = :id")
                        .param("id", id)
                        .update());
    }

    Optional<AssetRow> find(String id) {
        return jdbc.sql("select " + COLUMNS + " from media_asset where id = :id")
                .param("id", id)
                .query(MediaRepository::asset)
                .optional();
    }

    /** The assets of one owner, newest first or oldest first (index media_asset_owner_idx); the id makes the order total. */
    Slice list(UUID owner, String purpose, String status, boolean newestFirst, int page, int size) {
        String order = newestFirst ? " order by created_at desc, id" : " order by created_at asc, id";
        List<AssetRow> items = jdbc.sql("select " + COLUMNS + OWNED + order + " limit :limit offset :offset")
                .param("owner", owner)
                .param("purpose", purpose)
                .param("status", status)
                // boxed on purpose: param(String, int) would be read as param(Object value, int sqlType)
                .param("limit", Integer.valueOf(size))
                .param("offset", Long.valueOf((long) page * size))
                .query(MediaRepository::asset)
                .list();
        long total = jdbc.sql("select count(*) " + OWNED)
                .param("owner", owner)
                .param("purpose", purpose)
                .param("status", status)
                .query(Long.class)
                .single();
        return new Slice(items, total);
    }

    /** The variants of several assets in one query, in the order they were created. */
    List<VariantRow> variants(Collection<String> assetIds) {
        if (assetIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        select asset_id, kind, key, width, height, format, size_bytes
                        from media_variant where asset_id in (:ids) order by id
                        """)
                .param("ids", assetIds)
                .query((rs, row) -> new VariantRow(
                        rs.getString("asset_id"),
                        rs.getString("kind"),
                        rs.getString("key"),
                        rs.getInt("width"),
                        rs.getInt("height"),
                        rs.getString("format"),
                        rs.getLong("size_bytes")))
                .list();
    }

    private static AssetRow asset(ResultSet rs, int row) throws SQLException {
        return new AssetRow(
                rs.getString("id"),
                rs.getObject("owner_id", UUID.class),
                rs.getString("purpose"),
                rs.getString("status"),
                rs.getString("original_key"),
                rs.getString("content_type"),
                rs.getLong("size_bytes"),
                rs.getObject("width", Integer.class),
                rs.getObject("height", Integer.class),
                rs.getString("blurhash"),
                rs.getString("palette"),
                rs.getString("reject_reason"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("updated_at", OffsetDateTime.class).toInstant(),
                rs.getLong("version"));
    }
}
