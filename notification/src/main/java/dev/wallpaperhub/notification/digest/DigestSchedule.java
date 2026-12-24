package dev.wallpaperhub.notification.digest;

import dev.wallpaperhub.platform.lock.RedisLock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Starts the {@link DigestJob} by the cron expression of {@code notification.digest}, in one instance only: {@code lock:digest} (the job
 * name of keys.yaml) is taken for {@code lock-for} and <b>not released</b>, so an instance whose timer fires a moment later skips the run.
 * If Redis cannot be asked, the run does not happen. A run that misses somebody is tried
 * again by the same instance ({@link #RETRY_AFTER}).
 */
public class DigestSchedule {

    static final String JOB = "digest";

    /** Waits before the next try of a run that missed somebody. Together they stay inside the default lock of one hour. */
    static final List<Duration> RETRY_AFTER =
            List.of(Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(15));

    private static final Logger LOG = LoggerFactory.getLogger(DigestSchedule.class);

    private final RedisLock lock;
    private final DigestJob job;
    private final DigestProperties properties;
    private final ScheduledExecutorService retries;

    public DigestSchedule(
            RedisLock lock, DigestJob job, DigestProperties properties, ScheduledExecutorService retries) {
        this.lock = lock;
        this.job = job;
        this.properties = properties;
        this.retries = retries;
    }

    @Scheduled(cron = "${notification.digest.cron:0 0 9 * * MON}", zone = "${notification.digest.zone:UTC}")
    public void run() {
        try {
            if (lock.acquire(JOB, properties.lockFor()) == null) {
                LOG.debug("the job {} runs in another instance", JOB);
                return;
            }
        } catch (RuntimeException e) {
            String kind = e.getClass().getSimpleName();
            LOG.warn("the job {} failed: {}", JOB, kind);
            return;
        }
        attempt(0);
    }

    /** Another try is safe: the id of a mail carries the user and the week, so the queue takes it once. */
    private void attempt(int retried) {
        boolean incomplete;
        try {
            incomplete = job.run().incomplete();
        } catch (RuntimeException e) {
            String kind = e.getClass().getSimpleName();
            LOG.warn("the job {} failed: {}", JOB, kind);
            incomplete = true;
        }
        if (!incomplete) {
            return;
        }
        if (retried >= RETRY_AFTER.size()) {
            LOG.warn("the job {} is still incomplete after {} retries and is given up for this week", JOB, retried);
            return;
        }
        Duration wait = RETRY_AFTER.get(retried);
        LOG.warn("the job {} is incomplete: again in {} s", JOB, wait.toSeconds());
        var _ = retries.schedule(() -> attempt(retried + 1), wait.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** A retry that is still waiting is dropped with the instance. */
    public void close() {
        retries.shutdownNow();
    }
}
