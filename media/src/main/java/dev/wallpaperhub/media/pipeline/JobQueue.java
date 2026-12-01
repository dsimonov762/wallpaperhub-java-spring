package dev.wallpaperhub.media.pipeline;

import java.util.Optional;

/**
 * The queue of image-processing jobs ({@code queue:media:*} in contracts/db-schema/redis/keys.yaml). The database is the source of truth (an asset
 * that is {@code PROCESSING} needs a job); the queue only says what to do next, so a lost entry is not a lost asset: the sweep queues it again.
 */
public interface JobQueue {

    /** Adds a job for a new asset. */
    void enqueue(String assetId);

    /** The next job, or empty when there is none (never blocks). */
    Optional<Job> poll();

    /** Puts a job that failed back at the end of the queue, one attempt further. */
    void retry(Job job);

    /** Parks a job that failed for good, with the reason, where an operator can look at it. */
    void deadLetter(Job job, String reason);

    /** The number of jobs waiting. */
    long depth();
}
