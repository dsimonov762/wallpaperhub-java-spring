package dev.wallpaperhub.media.pipeline;

import dev.wallpaperhub.media.storage.Bucket;
import dev.wallpaperhub.media.storage.ObjectNotFoundException;
import dev.wallpaperhub.media.storage.ObjectStorage;
import dev.wallpaperhub.media.storage.PresignedUrl;
import dev.wallpaperhub.media.storage.StoredObject;
import dev.wallpaperhub.platform.problem.AppException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Object storage in memory that also remembers the {@code Cache-Control} and content type of what was put; {@code down} makes it fail. */
final class MemoryStorage implements ObjectStorage {

    /** An object as it was stored. */
    static final class Stored {
        private final byte[] data;
        private final String contentType;
        private final String cacheControl;
        private final Instant modified;

        Stored(byte[] data, String contentType, String cacheControl, Instant modified) {
            this.data = data;
            this.contentType = contentType;
            this.cacheControl = cacheControl;
            this.modified = modified;
        }

        Instant modified() {
            return modified;
        }

        byte[] data() {
            return data;
        }

        String contentType() {
            return contentType;
        }

        String cacheControl() {
            return cacheControl;
        }
    }

    /** The objects by {@code BUCKET/key}. */
    final Map<String, Stored> objects = new ConcurrentHashMap<>();

    volatile boolean down;

    /** Only writing fails: the original can still be read. */
    volatile boolean failPuts;

    @Override
    public void put(Bucket bucket, String key, byte[] data, String contentType, String cacheControl) {
        if (down || failPuts) {
            throw AppException.dependencyDown("storage");
        }
        objects.put(bucket + "/" + key, new Stored(data, contentType, cacheControl, Instant.now()));
    }

    /** An object that was written at {@code modified}, for the tests of the cleanup of old objects. */
    void putAged(Bucket bucket, String key, byte[] data, Instant modified) {
        objects.put(bucket + "/" + key, new Stored(data, "application/octet-stream", null, modified));
    }

    @Override
    public void scan(Bucket bucket, Consumer<StoredObject> visitor) {
        if (down) {
            throw AppException.dependencyDown("storage");
        }
        String prefix = bucket + "/";
        for (Map.Entry<String, Stored> entry : objects.entrySet()) {
            if (entry.getKey().startsWith(prefix)) {
                Stored stored = entry.getValue();
                visitor.accept(new StoredObject(
                        entry.getKey().substring(prefix.length()), stored.modified(), stored.data().length));
            }
        }
    }

    @Override
    public void download(Bucket bucket, String key, Path target) {
        if (down) {
            throw AppException.dependencyDown("storage");
        }
        Stored stored = objects.get(bucket + "/" + key);
        if (stored == null) {
            throw new ObjectNotFoundException("no object " + bucket + "/" + key);
        }
        try {
            Files.write(target, stored.data());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void delete(Bucket bucket, String key) {
        if (down) {
            throw AppException.dependencyDown("storage");
        }
        objects.remove(bucket + "/" + key);
    }

    @Override
    public PresignedUrl presign(Bucket bucket, String key, Duration validity) {
        throw new UnsupportedOperationException("not needed by the pipeline");
    }

    @Override
    public boolean reachable() {
        return !down;
    }
}
