package dev.wallpaperhub.media.asset;

import dev.wallpaperhub.media.storage.Bucket;
import dev.wallpaperhub.media.storage.ObjectStorage;
import dev.wallpaperhub.platform.problem.AppException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Object storage in memory; {@code down} makes every call fail like a storage that cannot be reached. */
final class FakeStorage implements ObjectStorage {

    record Stored(byte[] data, String contentType, String cacheControl) {}

    final Map<String, Stored> originals = new ConcurrentHashMap<>();
    volatile boolean down;

    @Override
    public void put(Bucket bucket, String key, byte[] data, String contentType, String cacheControl) {
        if (down) {
            throw AppException.dependencyDown("storage");
        }
        originals.put(bucket + "/" + key, new Stored(data, contentType, cacheControl));
    }

    @Override
    public void delete(Bucket bucket, String key) {
        if (down) {
            throw AppException.dependencyDown("storage");
        }
        originals.remove(bucket + "/" + key);
    }

    @Override
    public boolean reachable() {
        return !down;
    }
}
