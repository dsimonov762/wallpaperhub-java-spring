package dev.wallpaperhub.account.retention;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code account.retention.*} in application.yml: how long rows are kept (README 9 and 11) and how the daily jobs run.
 *
 * @param deletedUsers how long a soft-deleted user stays in the database before the purge removes the row (30 days, the owner's choice)
 * @param publishedOutbox how long a published row of {@code outbox_event} stays (README 5.6: 7 days)
 * @param batchSize how many rows one query or delete handles
 * @param maxPerRun the most users one purge run removes, so that a backlog cannot keep the lock for long; the rest waits for the next run
 * @param maxFailures after this many users that could not be purged the run stops (Keycloak or the database is probably away)
 */
@ConfigurationProperties("account.retention")
public record RetentionProperties(
        @DefaultValue("30d") Duration deletedUsers,
        @DefaultValue("7d") Duration publishedOutbox,
        @DefaultValue("100") int batchSize,
        @DefaultValue("1000") int maxPerRun,
        @DefaultValue("5") int maxFailures) {}
