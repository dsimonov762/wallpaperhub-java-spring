package dev.wallpaperhub.media.storage;

import java.time.Instant;

/** One entry of a bucket listing. */
public record StoredObject(String key, Instant lastModified, long sizeBytes) {}
