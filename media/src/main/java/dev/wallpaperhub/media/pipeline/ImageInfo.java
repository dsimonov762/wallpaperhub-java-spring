package dev.wallpaperhub.media.pipeline;

/**
 * What the header of an image says.
 *
 * @param orientation the EXIF orientation, 1 to 8 (1 when there is none); 5 to 8 turn the picture by a quarter, so width and height trade places
 */
record ImageInfo(int width, int height, int orientation) {

    private boolean turned() {
        return orientation >= 5 && orientation <= 8;
    }

    /** The width the picture has once it is upright. */
    int uprightWidth() {
        return turned() ? height : width;
    }

    /** The height the picture has once it is upright. */
    int uprightHeight() {
        return turned() ? width : height;
    }

    long pixels() {
        return (long) width * height;
    }
}
