package dev.wallpaperhub.media.asset;

/** A row of {@code media_variant}; {@code key} is the object key in the public bucket. */
record VariantRow(String assetId, String kind, String key, int width, int height, String format, long sizeBytes) {}
