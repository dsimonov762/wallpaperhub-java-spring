package dev.wallpaperhub.catalog.collection;

import java.time.Instant;
import java.util.List;

/** {@code Collection} of catalog.yaml. */
public record CollectionResponse(
        String id,
        String ownerId,
        String title,
        String description,
        List<String> wallpaperIds,
        Instant createdAt,
        Instant updatedAt) {}
