package dev.wallpaperhub.media.pipeline;

import dev.wallpaperhub.media.metrics.MediaMetrics;
import dev.wallpaperhub.media.storage.Bucket;
import dev.wallpaperhub.media.storage.ObjectNotFoundException;
import dev.wallpaperhub.media.storage.ObjectStorage;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * The pipeline of README 10 for one asset: fetch the original, read its header, refuse what is too big, too small or already there, derive the
 * blurhash, the perceptual hash and the palette, render the variants into the public bucket, and record the result.
 *
 * <p>A picture that cannot become a valid asset is <em>rejected</em> with a reason code ({@code media.reject-reason.*}); that is a result, not
 * an error. Anything else that goes wrong (storage or database unreachable, the image tool failing to run) is thrown, and the {@link ProcessingWorker}
 * tries again.
 */
@Service
class ProcessingService {

    /** What came of one job. */
    enum Result {
        READY,
        REJECTED,
        /** There was nothing to do: the asset is gone or already finished. */
        SKIPPED
    }

    /** A reason to refuse the picture; the code is stored in {@code media_asset.reject_reason}. */
    private static final class Rejection extends RuntimeException {

        private static final long serialVersionUID = 1L;
        private final String reason;

        Rejection(String reason, String detail, Throwable cause) {
            super(detail, cause);
            this.reason = reason;
        }
    }

    static final String CACHE_CONTROL = "public, max-age=31536000, immutable";
    private static final Logger LOG = LoggerFactory.getLogger(ProcessingService.class);
    /** The picture the analysis reads: small, so it costs nothing, and 16:9 like most of what is uploaded. */
    private static final int OVERVIEW_WIDTH = 96;

    private static final int OVERVIEW_HEIGHT = 54;

    private final PipelineRepository repository;
    private final ObjectStorage storage;
    private final ImageCodec codec;
    private final Moderation moderation;
    private final PipelineProperties properties;
    private final AssetEvents events;
    private final MediaMetrics metrics;

    ProcessingService(
            PipelineRepository repository,
            ObjectStorage storage,
            ImageCodec codec,
            Moderation moderation,
            PipelineProperties properties,
            AssetEvents events,
            MediaMetrics metrics) {
        this.repository = repository;
        this.storage = storage;
        this.codec = codec;
        this.moderation = moderation;
        this.properties = properties;
        this.events = events;
        this.metrics = metrics;
    }

    Result process(String assetId) {
        PendingAsset asset = repository.findProcessing(assetId).orElse(null);
        if (asset == null) {
            return Result.SKIPPED;
        }
        long started = System.nanoTime();
        Path directory = workDirectory();
        try {
            Result result = build(asset, directory);
            if (result == Result.READY) {
                events.finished(asset.id()); // after the commit of markReady; it does not throw
                metrics.processed("ready", sinceUpload(asset, started));
            }
            return result;
        } catch (Rejection rejection) {
            if (!repository.markRejected(asset.id(), rejection.reason)) {
                return Result.SKIPPED;
            }
            LOG.info("asset {} rejected: {} ({})", asset.id(), rejection.reason, rejection.getMessage());
            events.finished(asset.id());
            metrics.processed("rejected", sinceUpload(asset, started));
            return Result.REJECTED;
        } finally {
            removeQuietly(directory);
        }
    }

    /** The age of the asset when this job took it, plus the time this job has run since: the database's clock and the JVM's, never mixed. */
    private static double sinceUpload(PendingAsset asset, long startedNanos) {
        return asset.ageSeconds() + (System.nanoTime() - startedNanos) / 1_000_000_000.0;
    }

    /** Gives up on an asset whose job cannot succeed (after the last attempt): the owner sees {@code REJECTED} instead of {@code PROCESSING} forever. */
    boolean giveUp(String assetId) {
        double age =
                repository.findProcessing(assetId).map(PendingAsset::ageSeconds).orElse(0.0);
        boolean rejected = repository.markRejected(assetId, "OTHER");
        if (rejected) {
            events.finished(assetId);
            metrics.processed("gave_up", age);
        }
        return rejected;
    }

    private Result build(PendingAsset asset, Path directory) {
        Path original = directory.resolve("original");
        try {
            storage.download(Bucket.ORIGINALS, asset.originalKey(), original);
        } catch (ObjectNotFoundException e) {
            throw new Rejection("OTHER", "the original is not in the storage", e);
        }
        ImageInfo info = inspect(original);
        if (info.pixels() > properties.maxPixels()) {
            throw new Rejection("TOO_LARGE_PIXELS", info.pixels() + " pixels", null);
        }
        if (isTooSmall(asset.purpose(), info)) {
            throw new Rejection("TOO_SMALL", info.uprightWidth() + "x" + info.uprightHeight(), null);
        }
        boolean wallpaper = "WALLPAPER".equals(asset.purpose());
        if (wallpaper) {
            repository.findSameBytes(asset.id(), asset.sha256()).ifPresent(other -> {
                throw new Rejection("DUPLICATE", "the same bytes as " + other, null);
            });
        }

        Raster overview = overview(original, directory);
        String phash = ImageAnalysis.perceptualHash(overview);
        if (wallpaper) {
            repository.findSimilar(asset.id(), phash).ifPresent(other -> {
                throw new Rejection("DUPLICATE", "looks like " + other, null);
            });
        }
        if (!moderation.allows(asset, overview)) {
            throw new Rejection("MODERATION", "refused by the moderation hook", null);
        }
        String blurhash = ImageAnalysis.blurhash(overview, 4, 3);
        String palette = paletteJson(ImageAnalysis.palette(overview, 5));

        List<NewVariant> variants = variants(asset, info, original, directory);
        // if this fails the job is tried again: the objects are overwritten by the next attempt (same keys)
        boolean recorded = repository.markReady(
                asset.id(), info.uprightWidth(), info.uprightHeight(), phash, blurhash, palette, variants);
        if (!recorded) {
            removeObjects(variants);
            return Result.SKIPPED;
        }
        return Result.READY;
    }

    private ImageInfo inspect(Path original) {
        try {
            return codec.inspect(original);
        } catch (UnreadableImageException e) {
            throw new Rejection("UNSUPPORTED_FORMAT", e.getMessage(), e);
        }
    }

    private static boolean isTooSmall(String purpose, ImageInfo info) {
        return switch (purpose) {
            case "AVATAR" -> info.uprightWidth() < 128 || info.uprightHeight() < 128;
            case "BANNER" -> info.uprightWidth() < 1200 || info.uprightHeight() < 300;
            default -> info.uprightWidth() < 1920 || info.uprightHeight() < 1080;
        };
    }

    private Raster overview(Path original, Path directory) {
        Path png = directory.resolve("overview.png");
        render(original, png, OVERVIEW_WIDTH, OVERVIEW_HEIGHT, ImageCodec.Fit.STRETCH);
        try {
            BufferedImage image = ImageIO.read(png.toFile());
            if (image == null) {
                throw new Rejection("OTHER", "the overview could not be read", null);
            }
            return new Raster(image);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void render(Path source, Path target, int width, int height, ImageCodec.Fit fit) {
        try {
            codec.render(source, target, width, height, fit);
        } catch (UnreadableImageException e) {
            // the header was fine and the pixels are not: a damaged file
            throw new Rejection("OTHER", e.getMessage(), e);
        }
    }

    private List<NewVariant> variants(PendingAsset asset, ImageInfo info, Path original, Path directory) {
        // {purpose}/{yyyy}/{mm}/{assetId}/ of the original is also where the variants go (the layout of the seed data)
        String folder = asset.originalKey().substring(0, asset.originalKey().lastIndexOf('/') + 1);
        List<NewVariant> stored = new ArrayList<>();
        for (VariantSpec spec : VariantSpec.of(asset.purpose(), info)) {
            Path file = directory.resolve(spec.kind() + ".webp");
            render(original, file, spec.width(), spec.height(), spec.fit());
            ImageInfo made;
            try {
                made = codec.inspect(file);
            } catch (UnreadableImageException e) {
                throw new Rejection("OTHER", "a variant could not be read back", e);
            }
            String key = folder + spec.kind().toLowerCase(Locale.ROOT) + ".webp";
            try {
                byte[] data = Files.readAllBytes(file);
                storage.put(Bucket.PUBLIC, key, data, "image/webp", CACHE_CONTROL);
                stored.add(new NewVariant(spec.kind(), key, made.width(), made.height(), "webp", data.length));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return stored;
    }

    private void removeObjects(List<NewVariant> variants) {
        for (NewVariant variant : variants) {
            try {
                storage.delete(Bucket.PUBLIC, variant.key());
            } catch (RuntimeException e) {
                LOG.warn("a variant of an asset that is gone stays in object storage: {}", variant.key(), e);
            }
        }
    }

    private static String paletteJson(List<String> colours) {
        // #rrggbb needs no escaping
        return colours.stream().map(c -> "\"" + c + "\"").collect(Collectors.joining(",", "[", "]"));
    }

    private static Path workDirectory() {
        try {
            return Files.createTempDirectory("media-");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void removeQuietly(Path directory) {
        try (Stream<Path> files = Files.walk(directory)) {
            files.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    LOG.debug("a temporary file could not be removed: {}", path, e);
                }
            });
        } catch (IOException e) {
            LOG.debug("a temporary directory could not be removed: {}", directory, e);
        }
    }
}
