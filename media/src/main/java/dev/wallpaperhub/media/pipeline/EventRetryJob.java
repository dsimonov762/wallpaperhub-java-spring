package dev.wallpaperhub.media.pipeline;

import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Tries again the events that {@link KafkaAssetEvents} could not hand to Kafka. Every few seconds it takes entries from {@code queue:media:events}
 * (an atomic pop, so several instances do not publish the same one twice) until the queue is empty or one fails: a broker that is away fails the first
 * entry, which goes back to the end of the queue one attempt further, and the rest waits for the next run. After {@code media.events.max-attempts}
 * the entry goes to {@code queue:media:events-dead} and the log says so.
 */
@Component
class EventRetryJob {

    private static final Logger LOG = LoggerFactory.getLogger(EventRetryJob.class);
    private static final int BATCH = 50;

    private final JobQueue queue;
    private final AssetEvents events;
    private final EventsProperties properties;

    EventRetryJob(@Qualifier("eventQueue") JobQueue queue, AssetEvents events, EventsProperties properties) {
        this.queue = queue;
        this.events = events;
        this.properties = properties;
    }

    @Scheduled(fixedDelay = 5, initialDelay = 5, timeUnit = TimeUnit.SECONDS)
    void scheduled() {
        try {
            retry();
        } catch (RuntimeException e) {
            LOG.warn("the retry of events failed, it runs again", e);
        }
    }

    /** One run: how many events were delivered. */
    int retry() {
        int delivered = 0;
        for (int i = 0; i < BATCH; i++) {
            Optional<Job> next = queue.poll();
            if (next.isEmpty()) {
                break;
            }
            Job job = next.get();
            try {
                events.deliver(job.assetId());
                delivered++;
            } catch (RuntimeException e) {
                giveBack(job, e);
                break;
            }
        }
        if (delivered > 0) {
            LOG.info("{} events that had to wait were published", delivered);
        }
        return delivered;
    }

    private void giveBack(Job job, RuntimeException cause) {
        if (job.attempt() < properties.maxAttempts()) {
            LOG.debug(
                    "the event of asset {} still cannot be published (attempt {})",
                    job.assetId(),
                    job.attempt(),
                    cause);
            queue.retry(job);
            return;
        }
        LOG.error("the event of asset {} is given up after {} attempts", job.assetId(), job.attempt(), cause);
        queue.deadLetter(job, cause.getClass().getSimpleName());
    }
}
