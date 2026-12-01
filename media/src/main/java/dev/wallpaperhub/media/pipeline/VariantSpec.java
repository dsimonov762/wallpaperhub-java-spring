package dev.wallpaperhub.media.pipeline;

import java.util.List;

/**
 * One rendition to make: {@code kind} is the name in {@code media_variant.kind}, the box is {@code width} by {@code height} (README 10).
 */
record VariantSpec(String kind, int width, int height, ImageCodec.Fit fit) {

    /** The renditions of a purpose, for a picture that is {@code info} once upright. */
    static List<VariantSpec> of(String purpose, ImageInfo info) {
        return switch (purpose) {
            case "AVATAR" ->
                List.of(
                        new VariantSpec("AVATAR_512", 512, 512, ImageCodec.Fit.COVER),
                        new VariantSpec("AVATAR_128", 128, 128, ImageCodec.Fit.COVER),
                        new VariantSpec("AVATAR_48", 48, 48, ImageCodec.Fit.COVER));
            case "BANNER" ->
                List.of(
                        new VariantSpec("BANNER_1500", 1500, 500, ImageCodec.Fit.COVER),
                        new VariantSpec("BANNER_750", 750, 250, ImageCodec.Fit.COVER));
            default ->
                List.of(
                        new VariantSpec(
                                "FULL", info.uprightWidth(), info.uprightHeight(), ImageCodec.Fit.SHRINK_INSIDE),
                        wide("PREVIEW", 1280, info),
                        wide("THUMBNAIL", 320, info));
        };
    }

    /** A rendition {@code width} wide with the proportions of the picture; the height is rounded up so that the width, not the height, decides. */
    private static VariantSpec wide(String kind, int width, ImageInfo info) {
        int height = (int) Math.ceilDiv((long) width * info.uprightHeight(), info.uprightWidth());
        return new VariantSpec(kind, width, height, ImageCodec.Fit.SHRINK_INSIDE);
    }
}
