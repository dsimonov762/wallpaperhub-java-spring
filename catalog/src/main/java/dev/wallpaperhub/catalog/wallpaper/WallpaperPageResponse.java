package dev.wallpaperhub.catalog.wallpaper;

import java.util.List;

/** {@code WallpaperPage} of catalog.yaml: the pagination fields of README 5.2 and the items. */
public record WallpaperPageResponse(
        List<WallpaperResponse> items, int page, int size, long totalItems, int totalPages) {}
