package dev.wallpaperhub.media.pipeline;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/**
 * An {@link ImageCodec} with the JDK's own ImageIO, for the tests of the processing service that must run without libvips: it reads PNG and
 * writes PNG (whatever the extension of the target says), but it does the arithmetic of fitting like the real one. {@link VipsImageCodecTest}
 * is the test of the real tool.
 */
final class JavaImageCodec implements ImageCodec {

    @Override
    public ImageInfo inspect(Path file) {
        BufferedImage image = read(file);
        return new ImageInfo(image.getWidth(), image.getHeight(), 1);
    }

    @Override
    public void render(Path source, Path target, int width, int height, Fit fit) {
        BufferedImage image = read(source);
        int outWidth = width;
        int outHeight = height;
        BufferedImage out;
        if (fit == Fit.SHRINK_INSIDE) {
            double toWidth = (double) width / image.getWidth();
            double toHeight = (double) height / image.getHeight();
            double scale = Math.min(1.0, Math.min(toWidth, toHeight));
            outWidth = Math.max(1, (int) Math.round(image.getWidth() * scale));
            outHeight = Math.max(1, (int) Math.round(image.getHeight() * scale));
        }
        out = new BufferedImage(outWidth, outHeight, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = out.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        if (fit == Fit.COVER) {
            double scale = Math.max((double) width / image.getWidth(), (double) height / image.getHeight());
            int drawnWidth = (int) Math.ceil(image.getWidth() * scale);
            int drawnHeight = (int) Math.ceil(image.getHeight() * scale);
            int left = (width - drawnWidth) / 2;
            int top = (height - drawnHeight) / 2;
            graphics.drawImage(image, left, top, drawnWidth, drawnHeight, null);
        } else {
            graphics.drawImage(image, 0, 0, outWidth, outHeight, null);
        }
        graphics.dispose();
        try {
            ImageIO.write(out, "png", target.toFile());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static BufferedImage read(Path file) {
        try {
            BufferedImage image = ImageIO.read(file.toFile());
            if (image == null) {
                throw new UnreadableImageException("not an image");
            }
            return image;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
