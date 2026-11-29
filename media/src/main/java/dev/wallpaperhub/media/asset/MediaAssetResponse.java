package dev.wallpaperhub.media.asset;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** {@code MediaAsset} of media.yaml. The private original is never part of it. */
public record MediaAssetResponse(
        String id,
        UUID ownerId,
        String purpose,
        String status,
        String contentType,
        long sizeBytes,
        Integer width,
        Integer height,
        String blurhash,
        List<String> palette,
        List<MediaVariantResponse> variants,
        String rejectReason,
        Instant createdAt,
        Instant updatedAt) {}
