package dev.wallpaperhub.media.storage;

/**
 * What media-service needs from object storage. Every failure of the storage itself (not reachable, refused, too slow) is an
 * {@link dev.wallpaperhub.platform.problem.AppException} {@code 503 upstream.unavailable}: the caller can retry.
 */
public interface ObjectStorage {

    /** Stores {@code data} under {@code key}, replacing an object that is there. {@code cacheControl} may be {@code null}. */
    void put(Bucket bucket, String key, byte[] data, String contentType, String cacheControl);

    /** Removes an object; an object that is not there is not an error. */
    void delete(Bucket bucket, String key);

    /** Whether the buckets can be reached; for {@code /health/ready}. */
    boolean reachable();
}
