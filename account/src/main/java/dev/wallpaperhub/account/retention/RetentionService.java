package dev.wallpaperhub.account.retention;

import dev.wallpaperhub.account.keycloak.KeycloakAdmin;
import dev.wallpaperhub.platform.problem.AppException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * The work of the two daily jobs of README 11, without the lock and the schedule ({@link RetentionJobs}).
 *
 * <p>The purge removes a user for good, 30 days after the soft delete (the user was disabled in Keycloak then, and media-service removed the
 * images when it read {@code account.user.deleted.v1}). For each user it first removes the Keycloak user (an unknown one counts as done), then
 * the row: the other order would leave a Keycloak user that nobody can find any more, and the name would stay taken there. If the first step
 * works and the second fails, the next run does the first again (nothing to do) and the second again.
 */
@Service
class RetentionService {

    private static final Logger LOG = LoggerFactory.getLogger(RetentionService.class);

    /** What a purge run did. */
    record Purge(int purged, int failed) {}

    private final RetentionRepository repository;
    private final UserPurger purger;
    private final KeycloakAdmin keycloak;
    private final RetentionProperties properties;
    private final Clock clock;

    RetentionService(
            RetentionRepository repository,
            UserPurger purger,
            KeycloakAdmin keycloak,
            RetentionProperties properties,
            Clock clock) {
        this.repository = repository;
        this.purger = purger;
        this.keycloak = keycloak;
        this.properties = properties;
        this.clock = clock;
    }

    Purge purgeUsers() {
        Instant cutoff = clock.instant().minus(properties.deletedUsers());
        int purged = 0;
        int failed = 0;
        while (purged < properties.maxPerRun() && failed < properties.maxFailures()) {
            List<UUID> batch = repository.deletedBefore(cutoff, properties.batchSize());
            int purgedBefore = purged;
            for (UUID id : batch) {
                if (purged >= properties.maxPerRun() || failed >= properties.maxFailures()) {
                    break;
                }
                try {
                    keycloak.deleteUser(id);
                    if (purger.purge(id, cutoff)) {
                        purged++;
                    }
                } catch (RuntimeException e) {
                    failed++;
                    logFailure(id, e);
                }
            }
            if (batch.size() < properties.batchSize() || purged == purgedBefore) {
                break; // the last batch, or one where nothing could be removed (the same users would come again)
            }
        }
        return new Purge(purged, failed);
    }

    /**
     * A dependency that does not answer is the expected reason for a failure, and the same for every user of the run: one line that names
     * the reason, without a stack trace. Any other failure is unexpected and keeps its stack trace.
     */
    private static void logFailure(UUID id, RuntimeException e) {
        if (e instanceof AppException app && "upstream-unavailable".equals(app.slug())) {
            String reason = app.getMessage() + " " + app.args();
            LOG.warn("the user {} could not be purged, the next run tries again: {}", id, reason);
        } else {
            LOG.warn("the user {} could not be purged, the next run tries again", id, e);
        }
    }

    /** Removes the published outbox rows that are older than the retention; the rows that wait for Kafka are never touched. */
    int cleanOutbox() {
        Instant cutoff = clock.instant().minus(properties.publishedOutbox());
        int removed = 0;
        int batch;
        do {
            batch = repository.deletePublishedBefore(cutoff, properties.batchSize());
            removed += batch;
        } while (batch == properties.batchSize());
        return removed;
    }
}
