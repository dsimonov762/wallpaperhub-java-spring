package dev.wallpaperhub.media.asset;

/** The image formats of media.yaml, as decided from the content of a file. */
enum ImageFormat {
    JPEG("image/jpeg", "jpg"),
    PNG("image/png", "png"),
    WEBP("image/webp", "webp"),
    AVIF("image/avif", "avif");

    private final String contentType;
    private final String extension;

    ImageFormat(String contentType, String extension) {
        this.contentType = contentType;
        this.extension = extension;
    }

    String contentType() {
        return contentType;
    }

    /** The file extension of the stored original, as in the seed data: {@code original.jpg}. */
    String extension() {
        return extension;
    }
}
