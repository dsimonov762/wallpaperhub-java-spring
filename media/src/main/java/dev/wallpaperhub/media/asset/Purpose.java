package dev.wallpaperhub.media.asset;

import dev.wallpaperhub.platform.problem.AppException;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** What an image is uploaded for, and the limits that go with it (README 10, media.yaml). */
enum Purpose {
    AVATAR(5, EnumSet.of(ImageFormat.JPEG, ImageFormat.PNG, ImageFormat.WEBP)),
    BANNER(8, EnumSet.of(ImageFormat.JPEG, ImageFormat.PNG, ImageFormat.WEBP)),
    WALLPAPER(30, EnumSet.allOf(ImageFormat.class));

    private static final long MEGABYTE = 1_000_000L;

    private final int maxMegabytes;
    private final Set<ImageFormat> formats;

    Purpose(int maxMegabytes, Set<ImageFormat> formats) {
        this.maxMegabytes = maxMegabytes;
        this.formats = formats;
    }

    /** The value in the database and in the object key: {@code AVATAR} and {@code avatar}. */
    String keyPrefix() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    /** {@code 413 media.file-too-large}, the limit named in MB in the message. */
    void requireSize(long bytes) {
        if (bytes > maxMegabytes * MEGABYTE) {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("maxSize", maxMegabytes);
            throw new AppException(413, "payload-too-large", "media.file-too-large", args);
        }
    }

    /** {@code 415 media.unsupported-type}, with the types this purpose allows. */
    void requireFormat(ImageFormat format) {
        if (format == null || !formats.contains(format)) {
            String allowed = formats.stream().map(ImageFormat::contentType).collect(Collectors.joining(", "));
            throw new AppException(415, "unsupported-media", "media.unsupported-type", Map.of("allowed", allowed));
        }
    }
}
