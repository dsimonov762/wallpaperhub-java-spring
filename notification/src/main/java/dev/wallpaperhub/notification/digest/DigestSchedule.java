package dev.wallpaperhub.notification.digest;

import dev.wallpaperhub.platform.lock.RedisLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Starts the {@link DigestJob} by the cron expression of {@code notification.digest}, in one instance only: {@code lock:digest} (the job
 * name of keys.yaml) is taken for {@code lock-for} and <b>not released</b>, so an instance whose timer fires a moment later skips the run.
 * If Redis cannot be asked, the run does not happen. A failing run is logged and the next week's run happens as planned.
 */
public class DigestSchedule {

    static final String JOB = "digest";
    private static final Logger LOG = LoggerFactory.getLogger(DigestSchedule.class);

    private final RedisLock lock;
    private final DigestJob job;
    private final DigestProperties properties;

    public DigestSchedule(RedisLock lock, DigestJob job, DigestProperties properties) {
        this.lock = lock;
        this.job = job;
        this.properties = properties;
    }

    @Scheduled(cron = "${notification.digest.cron:0 0 9 * * MON}", zone = "${notification.digest.zone:UTC}")
    public void run() {
        try {
            if (lock.acquire(JOB, properties.lockFor()) == null) {
                LOG.debug("the job {} runs in another instance", JOB);
                return;
            }
            job.run();
        } catch (RuntimeException e) {
            String kind = e.getClass().getSimpleName();
            LOG.warn("the job {} failed: {}", JOB, kind);
        }
    }
}
