package dev.wallpaperhub.media.asset;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/** The type of an image from its first bytes (README 10, step 1): never from the file name or the {@code Content-Type} the client sent. */
final class ImageSniffer {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};

    private ImageSniffer() {}

    static Optional<ImageFormat> detect(byte[] data) {
        if (startsWith(data, JPEG)) {
            return Optional.of(ImageFormat.JPEG);
        }
        if (startsWith(data, PNG)) {
            return Optional.of(ImageFormat.PNG);
        }
        // WebP: a RIFF container whose form type is WEBP ("RIFF", 4 bytes of size, "WEBP")
        if (data.length >= 12 && text(data, 0).equals("RIFF") && text(data, 8).equals("WEBP")) {
            return Optional.of(ImageFormat.WEBP);
        }
        // AVIF: an ISO base media file whose first box is "ftyp" with the brand avif or avis (major or compatible)
        if (data.length >= 16 && text(data, 4).equals("ftyp") && hasAvifBrand(data)) {
            return Optional.of(ImageFormat.AVIF);
        }
        return Optional.empty();
    }

    /** The major brand is at byte 8, the minor version at 12, the compatible brands follow up to the end of the box (its size is at byte 0). */
    private static boolean hasAvifBrand(byte[] data) {
        long size = ByteBuffer.wrap(data, 0, 4).getInt() & 0xFFFFFFFFL;
        int end = (int) Math.min(Math.max(size, 16), data.length);
        if (isAvif(text(data, 8))) {
            return true;
        }
        for (int offset = 16; offset + 4 <= end; offset += 4) {
            if (isAvif(text(data, offset))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAvif(String brand) {
        return brand.equals("avif") || brand.equals("avis");
    }

    private static String text(byte[] data, int offset) {
        return new String(data, offset, 4, StandardCharsets.ISO_8859_1);
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
