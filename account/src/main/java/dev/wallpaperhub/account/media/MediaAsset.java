package dev.wallpaperhub.account.media;

import java.util.Comparator;
import java.util.List;

/** The part of {@code MediaAsset} of media.yaml that account-service uses. */
public record MediaAsset(String id, String ownerId, String purpose, String status, List<Variant> variants) {

    /** One rendition: {@code url} is public and immutable. */
    public record Variant(String kind, String url, int width, int height) {}

    public boolean rejected() {
        return "REJECTED".equals(status);
    }

    /**
     * The URL of the largest variant (the widest, then the tallest), or {@code null} while there is none: media fills
     * {@code variants} when the status becomes {@code READY}.
     */
    public String largestVariantUrl() {
        return variants.stream()
                .max(Comparator.comparingInt(Variant::width).thenComparingInt(Variant::height))
                .map(Variant::url)
                .orElse(null);
    }
}
