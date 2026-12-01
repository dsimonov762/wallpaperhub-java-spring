package dev.wallpaperhub.media.pipeline;

import dev.wallpaperhub.media.storage.Bucket;
import dev.wallpaperhub.media.storage.ObjectNotFoundException;
import dev.wallpaperhub.media.storage.ObjectStorage;
import dev.wallpaperhub.media.storage.PresignedUrl;
import dev.wallpaperhub.platform.problem.AppException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Object storage in memory that also remembers the {@code Cache-Control} and content type of what was put; {@code down} makes it fail. */
final class MemoryStorage implements ObjectStorage {

    /** An object as it was stored. */
    static final class Stored {
        private final byte[] data;
        private final String contentType;
        private final String cacheControl;

        Stored(byte[] data, String contentType, String cacheControl) {
            this.data = data;
            this.contentType = contentType;
            this.cacheControl = cacheControl;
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
        objects.put(bucket + "/" + key, new Stored(data, contentType, cacheControl));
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
