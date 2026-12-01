package dev.wallpaperhub.media.asset;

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
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Object storage in memory; {@code down} makes every call fail like a storage that cannot be reached. */
final class FakeStorage implements ObjectStorage {

    /** An object as it was stored. */
    static final class Stored {
        private final byte[] data;
        private final String contentType;

        Stored(byte[] data, String contentType) {
            this.data = data;
            this.contentType = contentType;
        }

        byte[] data() {
            return data;
        }

        String contentType() {
            return contentType;
        }
    }

    final Map<String, Stored> originals = new ConcurrentHashMap<>();
    volatile boolean down;

    @Override
    public void put(Bucket bucket, String key, byte[] data, String contentType, String cacheControl) {
        if (down) {
            throw AppException.dependencyDown("storage");
        }
        originals.put(bucket + "/" + key, new Stored(data, contentType));
    }

    @Override
    public void download(Bucket bucket, String key, Path target) {
        if (down) {
            throw AppException.dependencyDown("storage");
        }
        Stored stored = originals.get(bucket + "/" + key);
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
        originals.remove(bucket + "/" + key);
    }

    @Override
    public void scan(Bucket bucket, Consumer<StoredObject> visitor) {
        if (down) {
            throw AppException.dependencyDown("storage");
        }
        String prefix = bucket + "/";
        for (Map.Entry<String, Stored> entry : originals.entrySet()) {
            if (entry.getKey().startsWith(prefix)) {
                visitor.accept(new StoredObject(
                        entry.getKey().substring(prefix.length()),
                        Instant.EPOCH,
                        entry.getValue().data().length));
            }
        }
    }

    @Override
    public PresignedUrl presign(Bucket bucket, String key, Duration validity) {
        return new PresignedUrl(
                "http://storage.test/" + bucket.name().toLowerCase(Locale.ROOT) + "/" + key,
                Instant.parse("2026-11-30T10:00:00Z").plus(validity));
    }

    @Override
    public boolean reachable() {
        return !down;
    }
}
