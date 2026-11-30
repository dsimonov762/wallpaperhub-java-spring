package dev.wallpaperhub.media.asset;

import dev.wallpaperhub.platform.problem.AppException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** What an image is uploaded for, and the limits that go with it (README 10, media.yaml). */
enum Purpose {
    AVATAR(5, false),
    BANNER(8, false),
    WALLPAPER(30, true);

    private static final long MEGABYTE = 1_000_000L;

    private final int maxMegabytes;
    private final boolean avif;

    Purpose(int maxMegabytes, boolean avif) {
        this.maxMegabytes = maxMegabytes;
        this.avif = avif;
    }

    /** JPEG, PNG and WebP for every purpose; AVIF only for wallpapers (media.yaml). */
    private boolean allows(ImageFormat format) {
        return format != ImageFormat.AVIF || avif;
    }

    /** The value in the database and in the object key: {@code AVATAR} and {@code avatar}. */
    String keyPrefix() {
        return name().toLowerCase(Locale.ROOT);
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
        if (format == null || !allows(format)) {
            String allowed = Arrays.stream(ImageFormat.values())
                    .filter(this::allows)
                    .map(ImageFormat::contentType)
                    .collect(Collectors.joining(", "));
            throw new AppException(415, "unsupported-media", "media.unsupported-type", Map.of("allowed", allowed));
        }
    }
}
