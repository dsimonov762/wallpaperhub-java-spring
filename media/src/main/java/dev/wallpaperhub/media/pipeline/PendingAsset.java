package dev.wallpaperhub.media.pipeline;

import java.util.UUID;

/** An asset that waits for processing: the columns the pipeline needs. */
record PendingAsset(String id, UUID ownerId, String purpose, String originalKey, String sha256) {}
