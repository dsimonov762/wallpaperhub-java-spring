package dev.wallpaperhub.media.asset;

import java.time.Instant;
import java.util.UUID;

/** A row of {@code media_asset} without the columns the read side does not show (original_key, sha256, phash). {@code palette} is the jsonb as text. */
record AssetRow(
        String id,
        UUID ownerId,
        String purpose,
        String status,
        String contentType,
        long sizeBytes,
        Integer width,
        Integer height,
        String blurhash,
        String palette,
        String rejectReason,
        Instant createdAt,
        Instant updatedAt,
        long version) {}
