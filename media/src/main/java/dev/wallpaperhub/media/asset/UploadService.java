package dev.wallpaperhub.media.asset;

import dev.wallpaperhub.media.storage.Bucket;
import dev.wallpaperhub.media.storage.ObjectStorage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.HexFormat;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * The synchronous half of an upload (README 10, step 1): the size limit of the purpose, the type from the content, the original into the
 * private bucket, a row in {@code PROCESSING}. What the pipeline does after that (dimensions, variants, blurhash, rejection) is a later increment.
 *
 * <p>Not transactional on purpose: no database connection is held while the file goes to object storage. The object is written first;
 * if the row then cannot be written, the object is removed again (and when even that fails, the hourly orphan cleanup finds it).
 */
@Service
class UploadService {

    private static final Logger LOG = LoggerFactory.getLogger(UploadService.class);

    private final MediaRepository repository;
    private final ObjectStorage storage;
    private final Clock clock;

    UploadService(MediaRepository repository, ObjectStorage storage, Clock clock) {
        this.repository = repository;
        this.storage = storage;
        this.clock = clock;
    }

    UploadAccepted upload(UUID owner, Purpose purpose, MultipartFile file) {
        // the declared size first: a file that is too large is refused before it is read into memory
        purpose.requireSize(file.getSize());
        byte[] content = read(file);
        purpose.requireSize(content.length);
        ImageFormat format = ImageSniffer.detect(content).orElse(null);
        purpose.requireFormat(format);

        ZonedDateTime now = ZonedDateTime.now(clock.withZone(ZoneOffset.UTC));
        String id = "ast_" + Ulid.next(now.toInstant());
        // {purpose}/{yyyy}/{mm}/{assetId}/original.{ext}, the layout of the seed data
        String key = "%s/%04d/%02d/%s/original.%s"
                .formatted(purpose.keyPrefix(), now.getYear(), now.getMonthValue(), id, format.extension());

        storage.put(Bucket.ORIGINALS, key, content, format.contentType(), null);
        try {
            repository.insertProcessing(
                    id, owner, purpose.name(), key, format.contentType(), content.length, sha256(content));
        } catch (RuntimeException e) {
            removeOriginal(key);
            throw e;
        }
        return new UploadAccepted(id, "PROCESSING");
    }

    private void removeOriginal(String key) {
        try {
            storage.delete(Bucket.ORIGINALS, key);
        } catch (RuntimeException cleanup) {
            LOG.warn("an original without a row stays in object storage until the orphan cleanup: {}", key, cleanup);
        }
    }

    private static byte[] read(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("the uploaded file cannot be read", e);
        }
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            // every Java runtime has SHA-256 (it is required by the specification of the platform)
            throw new IllegalStateException(e);
        }
    }
}
