package dev.wallpaperhub.catalog.media;

import java.util.List;

/** The part of {@code MediaAsset} of media.yaml that catalog-service uses; {@code width}, {@code height} and {@code blurhash} are null until the asset is READY. */
public record MediaAsset(
        String id,
        String ownerId,
        String purpose,
        String status,
        Integer width,
        Integer height,
        String blurhash,
        List<String> palette,
        List<Variant> variants) {

    /** One rendition: {@code url} is public and immutable. */
    public record Variant(String kind, String url, int width, int height) {}

    public boolean ready() {
        return "READY".equals(status);
    }

    public boolean rejected() {
        return "REJECTED".equals(status);
    }
}
