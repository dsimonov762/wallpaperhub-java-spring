package dev.wallpaperhub.media.pipeline;

/**
 * The Kafka events of README 5.6 for an asset that has left {@code PROCESSING}: {@code media.asset.processed.v1} when it is {@code READY},
 * {@code media.asset.rejected.v1} when it is {@code REJECTED}. Which of the two follows from the row, so the same call serves a job that has just
 * finished and a retry that happens minutes later.
 */
interface AssetEvents {

    /**
     * The asset has just been committed as {@code READY} or {@code REJECTED}: tells Kafka, or, when that is not possible right now, remembers to try
     * again. Never throws: the asset is finished whether or not anybody hears about it.
     */
    void finished(String assetId);

    /** Hands the event of the asset to Kafka and returns when the broker has acknowledged it; throws when that did not work, so that the caller can try again. */
    void deliver(String assetId);
}
