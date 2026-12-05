package dev.wallpaperhub.account.retention;

import dev.wallpaperhub.account.audit.AuditWriter;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Removes one user from the database, in one transaction: the personal data of the user's audit rows, the row itself, and a
 * {@code USER_PURGED} audit row without actor (a system action). It is a bean of its own so that the transaction is a real one for
 * every user: one that cannot be removed does not roll back the others.
 */
@Service
class UserPurger {

    private final RetentionRepository repository;
    private final AuditWriter audit;

    UserPurger(RetentionRepository repository, AuditWriter audit) {
        this.repository = repository;
        this.audit = audit;
    }

    /**
     * Removes the user if it is still a deleted one older than the cutoff.
     *
     * @return false when the user is no longer there or is no longer a deleted one (restored, or purged by another
     *     instance)
     */
    @Transactional
    boolean purge(UUID id, Instant cutoff) {
        if (!repository.deleteUser(id, cutoff)) {
            return false;
        }
        repository.scrubAudit(id);
        audit.record(null, "USER_PURGED", id.toString(), null, null);
        return true;
    }
}
