package dev.wallpaperhub.media.asset;

import java.time.Instant;
import java.util.UUID;

/** A row of {@code media_asset} without the columns that are not needed yet (sha256, phash); {@code originalKey} is never shown to a client. {@code palette} is the jsonb as text. */
record AssetRow(
        String id,
        UUID ownerId,
        String purpose,
        String status,
        String originalKey,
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
