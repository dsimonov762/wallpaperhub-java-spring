package dev.wallpaperhub.media.pipeline;

import java.util.UUID;

/** An asset that waits for processing: the columns the pipeline needs, and how long ago it was uploaded (the database's clock). */
record PendingAsset(
        String id, UUID ownerId, String purpose, String originalKey, String sha256, double ageSeconds) {}
