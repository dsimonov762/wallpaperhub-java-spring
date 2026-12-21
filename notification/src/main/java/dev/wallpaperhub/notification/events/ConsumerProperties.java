package dev.wallpaperhub.notification.events;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code notification.consumer.*} in application.yml: the consumer of the five topics that make inbox entries. {@code
 * notification.events.enabled=false} switches it off as well.
 *
 * @param enabled with {@code false} the consumer does not start
 * @param groupId the consumer group; every notification instance uses the same, so an event is handled by one of them
 * @param firstRetryDelay how long an event waits in {@code <topic>.retry.1} before it is tried again
 * @param secondRetryDelay the same for {@code <topic>.retry.2}; after that it goes to {@code <topic>.dlq}
 * @param dedupTtl how long {@code dedup:notification:{eventId}} lives: longer than the retries and than any redelivery that is likely
 */
@ConfigurationProperties("notification.consumer")
public record ConsumerProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("notification") String groupId,
        @DefaultValue("5s") Duration firstRetryDelay,
        @DefaultValue("30s") Duration secondRetryDelay,
        @DefaultValue("7d") Duration dedupTtl) {}
