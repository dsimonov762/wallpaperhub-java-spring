package dev.wallpaperhub.media.pipeline;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code media.pipeline.*} in application.yml.
 *
 * @param workers threads that take jobs from the queue; each runs one libvips process at a time, so this is also the memory the pipeline may use
 * @param maxAttempts how often a job that fails for a reason that may pass (storage or database not reachable) is tried before it goes to the
 *     dead-letter queue and its asset is rejected
 * @param retryDelay the pause before a failed job is queued again, times the number of attempts so far
 * @param toolTimeout how long one run of the image tool may take
 * @param maxPixels the most pixels (width times height) a picture may have; more is {@code TOO_LARGE_PIXELS} and is never decoded (README 10 step 2)
 * @param stuckAfter an asset that is still {@code PROCESSING} after this long gets a new job (its job was lost: Redis was away, the service stopped)
 * @param giveUpAfter an asset that is still {@code PROCESSING} after this long is rejected
 */
@ConfigurationProperties("media.pipeline")
public record PipelineProperties(
        @DefaultValue("2") int workers,
        @DefaultValue("3") int maxAttempts,
        @DefaultValue("2s") Duration retryDelay,
        @DefaultValue("60s") Duration toolTimeout,
        @DefaultValue("100000000") long maxPixels,
        @DefaultValue("5m") Duration stuckAfter,
        @DefaultValue("1h") Duration giveUpAfter) {}
