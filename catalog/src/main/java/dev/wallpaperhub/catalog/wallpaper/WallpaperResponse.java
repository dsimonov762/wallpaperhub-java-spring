package dev.wallpaperhub.catalog.wallpaper;

import java.time.Instant;
import java.util.List;

/** {@code Wallpaper} of catalog.yaml. */
public record WallpaperResponse(
        String id,
        String title,
        String description,
        List<String> tags,
        String category,
        String status,
        String assetId,
        List<VariantResponse> variants,
        DimensionsResponse dimensions,
        List<String> palette,
        String blurhash,
        AuthorResponse author,
        int favoriteCount,
        boolean favoritedByMe,
        Instant createdAt,
        Instant updatedAt) {}
