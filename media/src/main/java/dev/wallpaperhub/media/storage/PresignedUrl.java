package dev.wallpaperhub.media.storage;

import java.time.Instant;

/** {@code PresignedUrl} of media.yaml. */
public record PresignedUrl(String url, Instant expiresAt) {}
