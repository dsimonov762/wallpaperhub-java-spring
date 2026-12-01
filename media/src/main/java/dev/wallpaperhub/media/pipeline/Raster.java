package dev.wallpaperhub.media.pipeline;

import java.awt.image.BufferedImage;

/** A small decoded picture, the input of {@link ImageAnalysis}. Alpha is ignored. */
final class Raster {

    private final int width;
    private final int height;
    private final int[] pixels;

    Raster(BufferedImage image) {
        this.width = image.getWidth();
        this.height = image.getHeight();
        this.pixels = image.getRGB(0, 0, width, height, null, 0, width);
    }

    int width() {
        return width;
    }

    int height() {
        return height;
    }

    /** The colour at x, y as {@code 0xRRGGBB}. */
    int rgb(int x, int y) {
        return pixels[y * width + x] & 0xFFFFFF;
    }
}
