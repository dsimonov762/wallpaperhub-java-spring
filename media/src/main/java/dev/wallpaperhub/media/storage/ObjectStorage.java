package dev.wallpaperhub.media.storage;

import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * What media-service needs from object storage. Every failure of the storage itself (not reachable, refused, too slow) is an
 * {@link dev.wallpaperhub.platform.problem.AppException} {@code 503 upstream.unavailable}: the caller can retry.
 */
public interface ObjectStorage {

    /** Stores {@code data} under {@code key}, replacing an object that is there. {@code cacheControl} may be {@code null}. */
    void put(Bucket bucket, String key, byte[] data, String contentType, String cacheControl);

    /**
     * Copies an object into {@code target}, a file that does not exist yet.
     *
     * @throws ObjectNotFoundException when there is no such object
     */
    void download(Bucket bucket, String key, Path target);

    /**
     * Calls {@code visitor} for every object of the bucket, page by page (the listing is not held in memory). Objects may be deleted from
     * inside the visitor.
     */
    void scan(Bucket bucket, Consumer<StoredObject> visitor);

    /** Removes an object; an object that is not there is not an error. */
    void delete(Bucket bucket, String key);

    /**
     * A URL that lets whoever holds it read one object for {@code validity}. It is computed locally, so it works while the storage is down,
     * and it names the <em>public</em> address of the storage (the one a browser can reach), not the one of the Docker network.
     */
    PresignedUrl presign(Bucket bucket, String key, java.time.Duration validity);

    /** Whether the buckets can be reached; for {@code /health/ready}. */
    boolean reachable();
}
