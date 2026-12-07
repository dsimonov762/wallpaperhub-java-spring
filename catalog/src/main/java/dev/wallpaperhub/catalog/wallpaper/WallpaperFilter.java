package dev.wallpaperhub.catalog.wallpaper;

import java.util.List;

/** The filters of {@code GET /wallpapers}; a null (or empty) one does not filter. */
record WallpaperFilter(String category, List<String> tags, String authorId, Integer minWidth, Integer minHeight) {}
