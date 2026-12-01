package dev.wallpaperhub.media.pipeline;

import java.nio.file.Path;

/**
 * Decoding and encoding of pictures: the part of the pipeline that needs a native library. The implementation is {@link VipsImageCodec}
 * (libvips); the analysis of the pixels ({@link ImageAnalysis}) is plain Java and does not depend on it.
 */
interface ImageCodec {

    /** How a picture is fitted into the box of {@link #render}. */
    enum Fit {
        /** Keeps the proportions, only ever shrinks: the result lies inside the box. */
        SHRINK_INSIDE,
        /** Fills the box exactly: scales (up if needed) and cuts the centre off. */
        COVER,
        /** Ignores the proportions: the result is exactly the box. Used for the small pictures the analysis reads. */
        STRETCH
    }

    /**
     * Reads the header only.
     *
     * @throws UnreadableImageException when the file is not an image the codec can read
     */
    ImageInfo inspect(Path file);

    /**
     * Writes {@code target} (its extension, {@code .webp} or {@code .png}, picks the format): upright (EXIF orientation applied), in sRGB, without
     * metadata, fitted into {@code width} by {@code height}.
     *
     * @throws UnreadableImageException when the file cannot be decoded
     */
    void render(Path source, Path target, int width, int height, Fit fit);
}
