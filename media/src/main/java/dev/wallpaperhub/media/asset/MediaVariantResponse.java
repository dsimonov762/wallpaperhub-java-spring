package dev.wallpaperhub.media.asset;

/** {@code MediaVariant} of media.yaml: one public rendition. */
public record MediaVariantResponse(String kind, String url, int width, int height, String format, long sizeBytes) {}
