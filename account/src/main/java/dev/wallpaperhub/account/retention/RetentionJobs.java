package dev.wallpaperhub.account.retention;

import dev.wallpaperhub.platform.lock.RedisLock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * "Outbox cleanup, daily" and "Purge soft-deleted users, daily" of README 11. Each runs under {@code lock:outbox-cleanup} and
 * {@code lock:purge-users} (keys.yaml), so that of several instances only one does the work; a run that finds the lock taken does nothing.
 * The interval and the first delay are ISO-8601 durations ({@code account.retention.interval}, default {@code PT24H}; {@code PT5M}); a
 * shorter interval is for trying it out.
 */
@Component
class RetentionJobs {

    static final String PURGE_JOB = "purge-users";
    static final String OUTBOX_JOB = "outbox-cleanup";
    static final Duration LOCK_VALIDITY = Duration.ofMinutes(15);

    private static final Logger LOG = LoggerFactory.getLogger(RetentionJobs.class);

    private final RetentionService service;
    private final RedisLock lock;

    RetentionJobs(RetentionService service, RedisLock lock) {
        this.service = service;
        this.lock = lock;
    }

    @Scheduled(
            fixedDelayString = "${account.retention.interval:PT24H}",
            initialDelayString = "${account.retention.initial-delay:PT5M}")
    void scheduledPurge() {
        purgeUsers();
    }

    @Scheduled(
            fixedDelayString = "${account.retention.interval:PT24H}",
            initialDelayString = "${account.retention.initial-delay:PT5M}")
    void scheduledOutboxCleanup() {
        cleanOutbox();
    }

    void purgeUsers() {
        String token = lock.acquire(PURGE_JOB, LOCK_VALIDITY);
        if (token == null) {
            return;
        }
        try {
            RetentionService.Purge result = service.purgeUsers();
            if (result.purged() > 0 || result.failed() > 0) {
                LOG.info("purge of deleted users: {} removed, {} failed", result.purged(), result.failed());
            }
        } catch (RuntimeException e) {
            LOG.warn("the purge of deleted users failed, it runs again later", e);
        } finally {
            lock.release(PURGE_JOB, token);
        }
    }

    void cleanOutbox() {
        String token = lock.acquire(OUTBOX_JOB, LOCK_VALIDITY);
        if (token == null) {
            return;
        }
        try {
            int removed = service.cleanOutbox();
            if (removed > 0) {
                LOG.info("outbox cleanup: {} published rows removed", removed);
            }
        } catch (RuntimeException e) {
            LOG.warn("the outbox cleanup failed, it runs again later", e);
        } finally {
            lock.release(OUTBOX_JOB, token);
        }
    }
}
