package dev.wallpaperhub.media.pipeline;

/** A rendition that was stored in the public bucket and is to be recorded in {@code media_variant}. */
record NewVariant(String kind, String key, int width, int height, String format, long sizeBytes) {}
