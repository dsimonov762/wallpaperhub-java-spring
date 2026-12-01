package dev.wallpaperhub.media.pipeline;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * {@link ImageCodec} on the libvips command line tools ({@code vipsheader} and {@code vips thumbnail}): the runtime image installs
 * {@code libvips-tools}. libvips reads JPEG, PNG, WebP and AVIF, applies the EXIF orientation, converts to sRGB and writes WebP, and it streams
 * the picture instead of holding it in memory, which matters in a container with a heap of a few hundred MB.
 *
 * <p>The tools' output goes to a file, never to this process's stdout or stderr (SERVICE-SPEC section 6: nothing but JSON there).
 */
final class VipsImageCodec implements ImageCodec {

    /** WebP quality of the variants (README 10: q80). */
    private static final String WEBP_OPTIONS = "[Q=80,strip]";

    private static final String PNG_OPTIONS = "[strip]";

    private final Duration timeout;

    VipsImageCodec(Duration timeout) {
        this.timeout = timeout;
    }

    @Override
    public ImageInfo inspect(Path file) {
        String output = run(List.of("vipsheader", "-a", file.toString()), file.getParent());
        int width = 0;
        int height = 0;
        int orientation = 1;
        for (String line : output.lines().toList()) {
            int colon = line.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String name = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            switch (name) {
                case "width" -> width = integer(value, 0);
                case "height" -> height = integer(value, 0);
                case "orientation" -> orientation = integer(value, 1);
                default -> {}
            }
        }
        if (width <= 0 || height <= 0) {
            throw new UnreadableImageException("the header has no size");
        }
        return new ImageInfo(width, height, orientation);
    }

    @Override
    public void render(Path source, Path target, int width, int height, Fit fit) {
        String options = target.getFileName().toString().endsWith(".png") ? PNG_OPTIONS : WEBP_OPTIONS;
        List<String> command = new ArrayList<>(List.of(
                "vips",
                "thumbnail",
                source.toString(),
                target + options,
                Integer.toString(width),
                "--height",
                Integer.toString(height)));
        switch (fit) {
            case SHRINK_INSIDE -> command.addAll(List.of("--size", "down"));
            case COVER -> command.addAll(List.of("--crop", "centre"));
            case STRETCH -> command.addAll(List.of("--size", "force"));
        }
        run(command, target.getParent());
    }

    private static int integer(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** Runs the tool; returns what it printed. Exit status 1 and 2 are the tool refusing the file; anything else is a failure to retry. */
    private String run(List<String> command, Path directory) {
        Path log = null;
        try {
            log = Files.createTempFile(directory, "vips-", ".log");
            ProcessBuilder builder =
                    new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile());
            // one thread per run: the pipeline runs several workers, and a container has little CPU and memory to share
            builder.environment().put("VIPS_CONCURRENCY", "1");
            Process process = builder.start();
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("%s did not finish in %s".formatted(command.get(0), timeout));
            }
            String output = Files.readString(log, StandardCharsets.UTF_8);
            int status = process.exitValue();
            if (status == 0) {
                return output;
            }
            if (status == 1 || status == 2) {
                throw new UnreadableImageException(abbreviated(output));
            }
            String detail = abbreviated(output);
            throw new IllegalStateException("%s ended with status %d: %s".formatted(command.get(0), status, detail));
        } catch (IOException e) {
            throw new IllegalStateException(command.get(0) + " could not be run", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(command.get(0) + " was interrupted", e);
        } finally {
            if (log != null) {
                try {
                    Files.deleteIfExists(log);
                } catch (IOException ignored) {
                    // a temporary file in a directory that is removed after the job anyway
                }
            }
        }
    }

    private static String abbreviated(String output) {
        String trimmed = output.strip();
        return trimmed.length() > 300 ? trimmed.substring(0, 300) : trimmed;
    }
}
