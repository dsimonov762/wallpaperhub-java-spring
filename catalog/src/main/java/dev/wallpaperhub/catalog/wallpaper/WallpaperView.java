package dev.wallpaperhub.catalog.wallpaper;

/** A wallpaper as the caller sees it, with the document's {@code version}, which is the {@code ETag}. */
public record WallpaperView(WallpaperResponse wallpaper, long version) {}
