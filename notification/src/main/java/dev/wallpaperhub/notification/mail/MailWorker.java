package dev.wallpaperhub.notification.mail;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Takes due jobs from the {@link MailQueue} and hands them to a {@link MailSender}. A mail that fails for a reason that can pass is
 * tried again after {@code retryDelay}, doubled each time up to {@code maxRetryDelay} (or the {@code Retry-After} of the provider, when
 * that is longer), until it is {@code giveUpAfter} old: a provider that is down for hours delays the mails, it does not lose them. A
 * mail that fails for good, or is too old, goes to the dead-letter list. Only the id of the job, the attempt and the class of the
 * failure are logged: the address and the text are not.
 */
public final class MailWorker implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(MailWorker.class);

    private final MailQueue queue;
    private final MailSender sender;
    private final MailProperties properties;
    private final ScheduledExecutorService scheduler;
    private final Clock clock;
    private final MailObserver observer;

    public MailWorker(
            MailQueue queue,
            MailSender sender,
            MailProperties properties,
            ScheduledExecutorService scheduler,
            Clock clock,
            MailObserver observer) {
        this.queue = queue;
        this.sender = sender;
        this.properties = properties;
        this.scheduler = scheduler;
        this.clock = clock;
        this.observer = observer;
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
        observe(job, true);
        LOG.info("mail {} sent for user {} (attempt {})", job.id(), job.userId(), job.attempt());
    }

    /** The metrics must never decide the fate of a mail. */
    private void observe(MailJob job, boolean sent) {
        try {
            String template = job.template() == null ? "unknown" : job.template();
            observer.tried(template, sent);
        } catch (RuntimeException e) {
            String kind = e.getClass().getSimpleName();
            LOG.warn("the metrics of mail {} could not be stored: {}", job.id(), kind);
        }
    }

    private void failed(MailJob job, boolean retryable, String why, Duration asked) {
        observe(job, false);
        try {
            String id = job.id();
            int attempt = job.attempt();
            Duration age = Duration.ofMillis(job.ageMillis(clock.millis()));
            boolean tooOld = age.compareTo(properties.giveUpAfter()) >= 0;
            if (retryable && !tooOld) {
                Duration delay = delay(attempt);
                delay = asked.compareTo(delay) > 0 ? asked : delay;
                queue.retry(job, delay);
                LOG.warn("mail {} failed (attempt {}: {}), again in {} s", id, attempt, why, delay.toSeconds());
            } else {
                String reason = tooOld ? "gave up after " + show(age) + ": " + why : why;
                queue.deadLetter(job, reason);
                LOG.error("mail {} for user {} is given up (attempt {}: {})", id, job.userId(), attempt, reason);
            }
        } catch (RuntimeException e) {
            String kind = e.getClass().getSimpleName();
            LOG.warn("the verdict on mail {} could not be stored: {}", job.id(), kind);
        }
    }

    private static String show(Duration age) {
        return age.toHours() >= 1 ? age.toHours() + " h" : age.toMinutes() + " min";
    }

    /** {@code retryDelay} after the first attempt, then twice as long each time, never longer than {@code maxRetryDelay}. */
    Duration delay(int attempt) {
        Duration delay = properties.retryDelay().multipliedBy(1L << Math.min(attempt - 1, 20));
        Duration longest = properties.maxRetryDelay();
        return delay.compareTo(longest) > 0 ? longest : delay;
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
