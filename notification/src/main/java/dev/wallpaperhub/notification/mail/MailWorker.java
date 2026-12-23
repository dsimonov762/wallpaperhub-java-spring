package dev.wallpaperhub.notification.mail;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Takes due jobs from the {@link MailQueue} and hands them to a {@link MailSender}. A mail that fails for a reason that can pass is
 * tried again after {@code retryDelay}, doubled each time (or the {@code Retry-After} of the provider, when that is longer), up to
 * {@code maxAttempts}; a mail that fails for good (or the last attempt)
 * goes to the dead-letter list. Only the id of the job, the attempt and the class of the failure are logged: the address and the text
 * are not.
 */
public final class MailWorker implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(MailWorker.class);

    private final MailQueue queue;
    private final MailSender sender;
    private final MailProperties properties;
    private final ScheduledExecutorService scheduler;

    public MailWorker(
            MailQueue queue, MailSender sender, MailProperties properties, ScheduledExecutorService scheduler) {
        this.queue = queue;
        this.sender = sender;
        this.properties = properties;
        this.scheduler = scheduler;
    }

    /** Starts the polling; the first look is after one interval. */
    public void start() {
        long every = properties.pollInterval().toMillis();
        // tick() never throws, and close() ends the polling: there is nothing to read from the future
        var _ = scheduler.scheduleWithFixedDelay(this::tick, every, every, TimeUnit.MILLISECONDS);
    }

    /** One look at the queue; never throws (a thread of the scheduler that threw would stop for good). */
    void tick() {
        try {
            List<MailJob> jobs = queue.claim(properties.batch(), properties.lease());
            for (MailJob job : jobs) {
                deliver(job);
            }
        } catch (RuntimeException e) {
            LOG.warn("the mail queue could not be worked: {}", e.getClass().getSimpleName());
        }
    }

    private void deliver(MailJob job) {
        try {
            sender.send(job);
        } catch (MailFailure failure) {
            failed(job, failure.retryable(), failure.getMessage(), failure.retryAfter());
            return;
        } catch (RuntimeException e) {
            failed(job, true, "unexpected " + e.getClass().getSimpleName(), Duration.ZERO);
            return;
        }
        try {
            queue.done(job);
        } catch (RuntimeException e) {
            // sent, but not marked: after the lease the job is taken again and the mail goes out twice
            // (better than lost)
            String kind = e.getClass().getSimpleName();
            LOG.warn("mail {} was sent but could not be marked: {}", job.id(), kind);
            return;
        }
        LOG.info("mail {} sent for user {} (attempt {})", job.id(), job.userId(), job.attempt());
    }

    private void failed(MailJob job, boolean retryable, String why, Duration asked) {
        try {
            String id = job.id();
            int attempt = job.attempt();
            if (retryable && attempt < properties.maxAttempts()) {
                Duration delay = delay(attempt);
                delay = asked.compareTo(delay) > 0 ? asked : delay;
                queue.retry(job, delay);
                LOG.warn("mail {} failed (attempt {}: {}), again in {} s", id, attempt, why, delay.toSeconds());
            } else {
                queue.deadLetter(job, why);
                LOG.error("mail {} for user {} is given up (attempt {}: {})", id, job.userId(), attempt, why);
            }
        } catch (RuntimeException e) {
            String kind = e.getClass().getSimpleName();
            LOG.warn("the verdict on mail {} could not be stored: {}", job.id(), kind);
        }
    }

    /** {@code retryDelay} after the first attempt, then twice as long each time. */
    Duration delay(int attempt) {
        return properties.retryDelay().multipliedBy(1L << Math.min(attempt - 1, 20));
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
