package dev.wallpaperhub.media.asset;

import dev.wallpaperhub.media.metrics.MediaMetrics;
import dev.wallpaperhub.media.pipeline.JobQueue;
import dev.wallpaperhub.media.storage.Bucket;
import dev.wallpaperhub.media.storage.ObjectStorage;
import dev.wallpaperhub.platform.id.Ulid;
import dev.wallpaperhub.platform.idempotency.Claim;
import dev.wallpaperhub.platform.idempotency.IdempotencyStore;
import dev.wallpaperhub.platform.idempotency.StoredResponse;
import dev.wallpaperhub.platform.problem.AppException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;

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
    private final IdempotencyStore idempotency;
    private final JsonMapper mapper;
    private final JobQueue queue;
    private final MediaMetrics metrics;

    UploadService(
            MediaRepository repository,
            ObjectStorage storage,
            Clock clock,
            IdempotencyStore idempotency,
            JsonMapper mapper,
            JobQueue queue,
            MediaMetrics metrics) {
        this.repository = repository;
        this.storage = storage;
        this.clock = clock;
        this.idempotency = idempotency;
        this.mapper = mapper;
        this.queue = queue;
        this.metrics = metrics;
    }

    /**
     * @param idempotencyKey the {@code Idempotency-Key} of the request, or {@code null}. With a key, the same request again (same purpose, same
     *     file) gets the first answer back and stores nothing a second time; the same key for another request is {@code 409
     *     idempotency.key-reused}, and while the first request still runs {@code 409 idempotency.in-progress}. Only an accepted upload is
     *     remembered: a request that failed gives the key back.
     */
    UploadAccepted upload(UUID owner, Purpose purpose, MultipartFile file, String idempotencyKey) {
        byte[] content;
        ImageFormat format;
        try {
            // the declared size first: a file that is too large is refused before it is read into memory
            purpose.requireSize(file.getSize());
            content = read(file);
            purpose.requireSize(content.length);
            format = ImageSniffer.detect(content).orElse(null);
            purpose.requireFormat(format);
        } catch (AppException e) {
            metrics.uploadRejected(purpose.name());
            throw e;
        }
        String contentHash = sha256(content);
        if (idempotencyKey == null) {
            return store(owner, purpose, content, format, contentHash);
        }

        String principal = owner.toString();
        // the request is identified by what it asks for: the method and path, the purpose, and the content of the file
        String requestHash =
                sha256(("POST /api/v1/media " + purpose.name() + " " + contentHash).getBytes(StandardCharsets.UTF_8));
        Claim claim = idempotency.claim(principal, idempotencyKey, requestHash);
        if (claim.outcome() == Claim.Outcome.REPLAY) {
            return mapper.readValue(claim.response().body(), UploadAccepted.class);
        }
        if (claim.outcome() == Claim.Outcome.REUSED) {
            throw AppException.conflict("idempotency.key-reused");
        }
        if (claim.outcome() == Claim.Outcome.IN_PROGRESS) {
            throw AppException.conflict("idempotency.in-progress");
        }
        UploadAccepted accepted;
        try {
            accepted = store(owner, purpose, content, format, contentHash);
        } catch (RuntimeException e) {
            release(principal, idempotencyKey);
            throw e;
        }
        try {
            idempotency.complete(
                    principal,
                    idempotencyKey,
                    new StoredResponse(
                            202,
                            Map.of("Location", "/api/v1/media/" + accepted.assetId()),
                            mapper.writeValueAsString(accepted)));
        } catch (RuntimeException e) {
            // the upload is done and the client must get its 202. A retry within the 60 s the key still has is answered
            // 409 in-progress; a later one stores a second asset.
            LOG.warn("the response of an accepted upload could not be stored for its Idempotency-Key", e);
        }
        return accepted;
    }

    private void release(String principal, String key) {
        try {
            idempotency.release(principal, key);
        } catch (RuntimeException e) {
            LOG.warn("an Idempotency-Key could not be given back; it expires by itself in 60 s", e);
        }
    }

    private UploadAccepted store(UUID owner, Purpose purpose, byte[] content, ImageFormat format, String contentHash) {
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(ZoneOffset.UTC));
        String id = "ast_" + Ulid.next(now.toInstant());
        // {purpose}/{yyyy}/{mm}/{assetId}/original.{ext}, the layout of the seed data
        String key = "%s/%04d/%02d/%s/original.%s"
                .formatted(purpose.keyPrefix(), now.getYear(), now.getMonthValue(), id, format.extension());

        storage.put(Bucket.ORIGINALS, key, content, format.contentType(), null);
        try {
            repository.insertProcessing(
                    id, owner, purpose.name(), key, format.contentType(), content.length, contentHash);
        } catch (RuntimeException e) {
            removeOriginal(key);
            throw e;
        }
        enqueue(id);
        metrics.uploadAccepted(purpose.name());
        return new UploadAccepted(id, "PROCESSING");
    }

    /** The upload is accepted either way: an asset without a job is found by the sweep of stuck assets (a few minutes later). */
    private void enqueue(String id) {
        try {
            queue.enqueue(id);
        } catch (RuntimeException e) {
            LOG.warn("no processing job could be queued for {}; the sweep of stuck assets will do it", id, e);
        }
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
