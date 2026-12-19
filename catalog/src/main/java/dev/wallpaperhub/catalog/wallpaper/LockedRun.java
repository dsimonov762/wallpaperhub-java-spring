package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.lock.RedisLock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A job that runs in one instance at a time (README 11: {@code lock:{job}}). The lock is taken for {@code validity}, a little less than the
 * interval of the job, and <b>not released</b>: it runs out by itself, so a second instance whose timer fires a moment later finds it
 * still taken and skips the run, which is what "once per interval in the whole service" needs. A holder that dies loses nothing: the
 * next window is free. If Redis cannot be asked, the run does not happen (and the caller logs it).
 */
final class LockedRun implements Runnable {

    private static final Logger LOG = LoggerFactory.getLogger(LockedRun.class);

    private final RedisLock lock;
    private final String job;
    private final Duration validity;
    private final Runnable work;

    LockedRun(RedisLock lock, String job, Duration validity, Runnable work) {
        this.lock = lock;
        this.job = job;
        this.validity = validity;
        this.work = work;
    }

    @Override
    public void run() {
        if (lock.acquire(job, validity) == null) {
            LOG.debug("the job {} runs in another instance", job);
            return;
        }
        work.run();
    }
}
