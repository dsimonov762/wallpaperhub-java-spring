package dev.wallpaperhub.notification.mail;

import java.time.Duration;
import java.util.List;

/**
 * The e-mail delivery queue ({@code queue:email:*} in contracts/db-schema/redis/keys.yaml). A job that a worker has taken is leased:
 * when the worker dies without a verdict the job comes back after the lease, so a mail is sent at least once.
 */
public interface MailQueue {

    /**
     * Adds a job that is due at once.
     *
     * @return false when a job of this id was queued before (a repeated event), then nothing is added
     */
    boolean enqueue(MailJob job);

    /** Takes up to {@code max} jobs that are due, and leases them for {@code lease}; also gives back the jobs whose lease ran out. */
    List<MailJob> claim(int max, Duration lease);

    /** The job was sent. */
    void done(MailJob job);

    /** The job failed: it is due again after {@code delay}, one attempt further. */
    void retry(MailJob job, Duration delay);

    /** The job failed for good: it goes to the dead-letter list with the reason (30 days, the newest 1000). */
    void deadLetter(MailJob job, String reason);

    /** The number of jobs that are waiting or leased. */
    long depth();

    /** The number of jobs on the dead-letter list (they wait for a person: see notification/ops/requeue-dead-mail.lua). */
    long deadLetters();
}
