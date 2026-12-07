package dev.wallpaperhub.catalog.wallpaper;

/** {@code Variant} of catalog.yaml: one rendition of the image. */
public record VariantResponse(String kind, String url, int width, int height) {}
