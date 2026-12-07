package dev.wallpaperhub.catalog.wallpaper;

/** The size of the full image; the whole object is null while the wallpaper is {@code PENDING_MEDIA}. */
public record DimensionsResponse(int width, int height) {}
