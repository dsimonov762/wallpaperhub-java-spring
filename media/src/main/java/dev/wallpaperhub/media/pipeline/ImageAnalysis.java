package dev.wallpaperhub.media.pipeline;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * What the pipeline derives from the pixels: a blurhash, a perceptual hash and a palette. The algorithms are the ones of the seed data builder
 * (the template's seed/build.py), so an uploaded picture gets the kind of values the seeded ones have: a 4x3 blurhash, a 64-bit difference hash
 * (9x8 greyscale, each bit is "left is brighter than right") and the five dominant colours, most frequent first.
 */
final class ImageAnalysis {

    private static final String BASE83 =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#$%*+,-.:;=?@[]^_{|}~";
    private static final double[] LINEAR = new double[256];

    static {
        for (int i = 0; i < 256; i++) {
            double v = i / 255.0;
            LINEAR[i] = v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
        }
    }

    private ImageAnalysis() {}

    /** The blurhash with {@code cx} by {@code cy} components (README: 4x3). */
    static String blurhash(Raster raster, int cx, int cy) {
        int w = raster.width();
        int h = raster.height();
        double[][] factors = new double[cx * cy][3];
        for (int j = 0; j < cy; j++) {
            for (int i = 0; i < cx; i++) {
                double norm = i == 0 && j == 0 ? 1 : 2;
                double r = 0;
                double g = 0;
                double b = 0;
                for (int y = 0; y < h; y++) {
                    double basisY = Math.cos(Math.PI * j * y / h);
                    for (int x = 0; x < w; x++) {
                        double basis = Math.cos(Math.PI * i * x / w) * basisY;
                        int rgb = raster.rgb(x, y);
                        r += basis * LINEAR[rgb >> 16 & 0xFF];
                        g += basis * LINEAR[rgb >> 8 & 0xFF];
                        b += basis * LINEAR[rgb & 0xFF];
                    }
                }
                double scale = norm / ((double) w * h);
                factors[j * cx + i] = new double[] {r * scale, g * scale, b * scale};
            }
        }
        StringBuilder out = new StringBuilder();
        out.append(base83(cx - 1 + (cy - 1) * 9, 1));
        double[] dc = factors[0];
        int quantisedMax = 0;
        double maxValue = 1;
        if (factors.length > 1) {
            double max = 0;
            for (int k = 1; k < factors.length; k++) {
                for (double c : factors[k]) {
                    max = Math.max(max, Math.abs(c));
                }
            }
            quantisedMax = (int) Math.max(0, Math.min(82, Math.floor(max * 166 - 0.5)));
            maxValue = (quantisedMax + 1) / 166.0;
        }
        out.append(base83(quantisedMax, 1));
        out.append(base83((toSrgb(dc[0]) << 16) + (toSrgb(dc[1]) << 8) + toSrgb(dc[2]), 4));
        for (int k = 1; k < factors.length; k++) {
            int qr = quantiseAc(factors[k][0] / maxValue);
            int qg = quantiseAc(factors[k][1] / maxValue);
            int qb = quantiseAc(factors[k][2] / maxValue);
            out.append(base83(qr * 361 + qg * 19 + qb, 2));
        }
        return out.toString();
    }

    private static int quantiseAc(double value) {
        double signedRoot = Math.copySign(Math.sqrt(Math.abs(value)), value);
        return (int) Math.max(0, Math.min(18, Math.floor(signedRoot * 9 + 9.5)));
    }

    private static int toSrgb(double linear) {
        double v = Math.max(0, Math.min(1, linear));
        return v <= 0.0031308
                ? (int) (v * 12.92 * 255 + 0.5)
                : (int) ((1.055 * Math.pow(v, 1 / 2.4) - 0.055) * 255 + 0.5);
    }

    private static String base83(int value, int length) {
        StringBuilder out = new StringBuilder();
        int divisor = 1;
        for (int i = 1; i < length; i++) {
            divisor *= 83;
        }
        for (int i = 0; i < length; i++) {
            out.append(BASE83.charAt(value / divisor % 83));
            divisor /= 83;
        }
        return out.toString();
    }

    /** The 64-bit difference hash as 64 characters {@code 0} and {@code 1}, the form of {@code media_asset.phash} (bit(64)). */
    static String perceptualHash(Raster raster) {
        double[][] grey = new double[8][9];
        for (int ty = 0; ty < 8; ty++) {
            for (int tx = 0; tx < 9; tx++) {
                grey[ty][tx] = averageLuma(raster, tx, ty, 9, 8);
            }
        }
        StringBuilder bits = new StringBuilder(64);
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                bits.append(grey[y][x] > grey[y][x + 1] ? '1' : '0');
            }
        }
        return bits.toString();
    }

    /** The mean brightness of cell tx, ty when the picture is cut into {@code cols} by {@code rows} cells. */
    private static double averageLuma(Raster raster, int tx, int ty, int cols, int rows) {
        int x0 = tx * raster.width() / cols;
        int x1 = Math.max(x0 + 1, (tx + 1) * raster.width() / cols);
        int y0 = ty * raster.height() / rows;
        int y1 = Math.max(y0 + 1, (ty + 1) * raster.height() / rows);
        double sum = 0;
        int count = 0;
        for (int y = y0; y < y1 && y < raster.height(); y++) {
            for (int x = x0; x < x1 && x < raster.width(); x++) {
                int rgb = raster.rgb(x, y);
                sum += 0.299 * (rgb >> 16 & 0xFF) + 0.587 * (rgb >> 8 & 0xFF) + 0.114 * (rgb & 0xFF);
                count++;
            }
        }
        return count == 0 ? 0 : sum / count;
    }

    /** Up to {@code count} dominant colours as {@code #rrggbb}, the most frequent first (median cut). */
    static List<String> palette(Raster raster, int count) {
        int[] all = new int[raster.width() * raster.height()];
        for (int y = 0; y < raster.height(); y++) {
            for (int x = 0; x < raster.width(); x++) {
                all[y * raster.width() + x] = raster.rgb(x, y);
            }
        }
        List<int[]> boxes = new ArrayList<>();
        boxes.add(all);
        while (boxes.size() < count) {
            int[] largest = null;
            for (int[] box : boxes) {
                if (box.length > 1 && widestRange(box) > 0 && (largest == null || box.length > largest.length)) {
                    largest = box;
                }
            }
            if (largest == null) {
                break;
            }
            int channel = widestChannel(largest);
            int[] sorted = sortedBy(largest, channel);
            int middle = sorted.length / 2;
            boxes.remove(largest);
            boxes.add(Arrays.copyOfRange(sorted, 0, middle));
            boxes.add(Arrays.copyOfRange(sorted, middle, sorted.length));
        }
        boxes.sort(Comparator.comparingInt((int[] box) -> box.length).reversed());
        List<String> colours = new ArrayList<>();
        for (int[] box : boxes) {
            String hex = average(box);
            if (!colours.contains(hex)) {
                colours.add(hex);
            }
        }
        return colours;
    }

    private static int channel(int rgb, int channel) {
        return rgb >> (16 - 8 * channel) & 0xFF;
    }

    private static int widestRange(int[] box) {
        int widest = 0;
        for (int c = 0; c < 3; c++) {
            widest = Math.max(widest, range(box, c));
        }
        return widest;
    }

    private static int widestChannel(int[] box) {
        int best = 0;
        int bestRange = -1;
        for (int c = 0; c < 3; c++) {
            int range = range(box, c);
            if (range > bestRange) {
                best = c;
                bestRange = range;
            }
        }
        return best;
    }

    private static int range(int[] box, int channel) {
        int min = 255;
        int max = 0;
        for (int rgb : box) {
            int v = channel(rgb, channel);
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        return max - min;
    }

    private static int[] sortedBy(int[] box, int channel) {
        Integer[] boxed = new Integer[box.length];
        for (int i = 0; i < box.length; i++) {
            boxed[i] = box[i];
        }
        Arrays.sort(boxed, Comparator.comparingInt((Integer rgb) -> channel(rgb, channel)));
        int[] sorted = new int[box.length];
        for (int i = 0; i < box.length; i++) {
            sorted[i] = boxed[i];
        }
        return sorted;
    }

    private static String average(int[] box) {
        long r = 0;
        long g = 0;
        long b = 0;
        for (int rgb : box) {
            r += rgb >> 16 & 0xFF;
            g += rgb >> 8 & 0xFF;
            b += rgb & 0xFF;
        }
        int n = Math.max(1, box.length);
        return "#%02x%02x%02x".formatted(r / n, g / n, b / n);
    }
}
