package dev.wallpaperhub.media.pipeline;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/** What the pipeline reads and writes of {@code media_asset} and {@code media_variant}. Plain SQL, like the rest of the module. */
@Repository
class PipelineRepository {

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;

    PipelineRepository(JdbcClient jdbc, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    /** The asset, if it still waits for processing (a deleted, finished or rejected one is not worked on). */
    Optional<PendingAsset> findProcessing(String id) {
        return jdbc.sql("""
                        select id, owner_id, purpose, original_key, sha256,
                               extract(epoch from (now() - created_at)) as age_seconds
                        from media_asset where id = :id and status = 'PROCESSING'
                        """)
                .param("id", id)
                .query((rs, row) -> new PendingAsset(
                        rs.getString("id"),
                        rs.getObject("owner_id", UUID.class),
                        rs.getString("purpose"),
                        rs.getString("original_key"),
                        rs.getString("sha256"),
                        rs.getDouble("age_seconds")))
                .optional();
    }

    /** A wallpaper that is {@code READY} and has the same bytes as this one. */
    Optional<String> findSameBytes(String id, String sha256) {
        return jdbc.sql("""
                        select id from media_asset
                        where purpose = 'WALLPAPER' and status = 'READY' and sha256 = :sha and id <> :id
                        limit 1
                        """)
                .param("sha", sha256)
                .param("id", id)
                .query(String.class)
                .optional();
    }

    /** A wallpaper that is {@code READY} and looks like this one: at most 6 of the 64 bits of the perceptual hash differ (schema comment of phash). */
    Optional<String> findSimilar(String id, String phash) {
        return jdbc.sql("""
                        select id from media_asset
                        where purpose = 'WALLPAPER' and status = 'READY' and phash is not null and id <> :id
                          and bit_count(phash # cast(:phash as bit(64))) <= 6
                        limit 1
                        """)
                .param("phash", phash)
                .param("id", id)
                .query(String.class)
                .optional();
    }

    /**
     * Records the result in one transaction: the asset becomes {@code READY} and its variants are inserted.
     *
     * @return false when the asset is no longer {@code PROCESSING} (deleted or rejected meanwhile); nothing is written then
     */
    boolean markReady(
            String id,
            int width,
            int height,
            String phash,
            String blurhash,
            String paletteJson,
            List<NewVariant> variants) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            int changed = jdbc.sql("""
                            update media_asset
                            set status = 'READY', width = :width, height = :height, phash = cast(:phash as bit(64)),
                                blurhash = :blurhash, palette = cast(:palette as jsonb), updated_at = now(), version = version + 1
                            where id = :id and status = 'PROCESSING'
                            """)
                    .param("width", Integer.valueOf(width))
                    .param("height", Integer.valueOf(height))
                    .param("phash", phash)
                    .param("blurhash", blurhash)
                    .param("palette", paletteJson)
                    .param("id", id)
                    .update();
            if (changed == 0) {
                return false;
            }
            for (NewVariant variant : variants) {
                jdbc.sql("""
                                insert into media_variant (asset_id, kind, key, width, height, format, size_bytes)
                                values (:asset, :kind, :key, :width, :height, :format, :size)
                                """)
                        .param("asset", id)
                        .param("kind", variant.kind())
                        .param("key", variant.key())
                        .param("width", Integer.valueOf(variant.width()))
                        .param("height", Integer.valueOf(variant.height()))
                        .param("format", variant.format())
                        .param("size", Long.valueOf(variant.sizeBytes()))
                        .update();
            }
            return true;
        }));
    }

    /**
     * Marks the asset {@code REJECTED} with the given reason, but only while it is still {@code PROCESSING}.
     *
     * @return false when the asset is no longer {@code PROCESSING}
     */
    boolean markRejected(String id, String reason) {
        return jdbc.sql("""
                        update media_asset
                        set status = 'REJECTED', reject_reason = :reason, updated_at = now(), version = version + 1
                        where id = :id and status = 'PROCESSING'
                        """).param("reason", reason).param("id", id).update() > 0;
    }

    /** Assets that have been {@code PROCESSING} for longer than {@code staleBefore} but not yet as long as {@code abandonedBefore} (index media_asset_stuck_idx). */
    List<String> stuck(Instant staleBefore, Instant abandonedBefore, int limit) {
        return jdbc.sql("""
                        select id from media_asset
                        where status = 'PROCESSING' and created_at < :stale and created_at >= :abandoned
                        order by created_at limit :limit
                        """)
                .param("stale", at(staleBefore))
                .param("abandoned", at(abandonedBefore))
                .param("limit", Integer.valueOf(limit))
                .query(String.class)
                .list();
    }

    /** Assets that have been {@code PROCESSING} since before {@code abandonedBefore}. */
    List<String> abandoned(Instant abandonedBefore, int limit) {
        return jdbc.sql("""
                        select id from media_asset
                        where status = 'PROCESSING' and created_at < :abandoned
                        order by created_at limit :limit
                        """)
                .param("abandoned", at(abandonedBefore))
                .param("limit", Integer.valueOf(limit))
                .query(String.class)
                .list();
    }

    /** What the Kafka event of an asset is made of, whatever its status. */
    Optional<EventAsset> findForEvent(String id) {
        return jdbc.sql("""
                        select id, owner_id, purpose, status, width, height, blurhash, cast(palette as text) as palette,
                               reject_reason, version, updated_at
                        from media_asset where id = :id
                        """)
                .param("id", id)
                .query((rs, row) -> new EventAsset(
                        rs.getString("id"),
                        rs.getObject("owner_id", UUID.class),
                        rs.getString("purpose"),
                        rs.getString("status"),
                        rs.getObject("width", Integer.class),
                        rs.getObject("height", Integer.class),
                        rs.getString("blurhash"),
                        rs.getString("palette"),
                        rs.getString("reject_reason"),
                        rs.getLong("version"),
                        rs.getObject("updated_at", OffsetDateTime.class).toInstant()))
                .optional();
    }

    /** The variants of an asset, in the order they were created. */
    List<NewVariant> variantsOf(String assetId) {
        return jdbc.sql("""
                        select kind, key, width, height, format, size_bytes
                        from media_variant where asset_id = :id order by id
                        """)
                .param("id", assetId)
                .query((rs, row) -> new NewVariant(
                        rs.getString("kind"),
                        rs.getString("key"),
                        rs.getInt("width"),
                        rs.getInt("height"),
                        rs.getString("format"),
                        rs.getLong("size_bytes")))
                .list();
    }

    /** Which of these keys are the {@code original_key} of an asset. */
    Set<String> knownOriginals(Collection<String> keys) {
        if (keys.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(jdbc.sql("select original_key from media_asset where original_key in (:keys)")
                .param("keys", keys)
                .query(String.class)
                .list());
    }

    /** Which of these keys are the {@code key} of a variant. */
    Set<String> knownVariants(Collection<String> keys) {
        if (keys.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(jdbc.sql("select key from media_variant where key in (:keys)")
                .param("keys", keys)
                .query(String.class)
                .list());
    }

    private static OffsetDateTime at(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
