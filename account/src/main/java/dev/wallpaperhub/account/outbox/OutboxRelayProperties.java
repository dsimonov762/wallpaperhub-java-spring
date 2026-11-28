package dev.wallpaperhub.account.outbox;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code outbox.relay.*} in application.yml. The two addresses come from {@code KAFKA_BOOTSTRAP_SERVERS} and
 * {@code SCHEMA_REGISTRY_URL} (SERVICE-SPEC section 3); the rest are the numbers of README 4.3.
 *
 * @param enabled the feature toggle: with {@code false} nothing is published, the rows wait in the table, and the service does not need Kafka
 * @param pollInterval the wait between two batches when there was nothing to do
 * @param batchSize rows per batch ({@code LIMIT} of the relay query)
 * @param sendTimeout how long a batch waits for the broker's acknowledgements, also the {@code delivery.timeout.ms} of the producer
 * @param maxBackoff the longest wait after failures; it starts at {@code pollInterval} and doubles
 * @param schemaCacheTtl how long a schema from Schema Registry is used before it is asked again
 */
@ConfigurationProperties("outbox.relay")
public record OutboxRelayProperties(
        @DefaultValue("true") boolean enabled,
        String bootstrapServers,
        String schemaRegistryUrl,
        @DefaultValue("500ms") Duration pollInterval,
        @DefaultValue("100") int batchSize,
        @DefaultValue("10s") Duration sendTimeout,
        @DefaultValue("30s") Duration maxBackoff,
        @DefaultValue("60s") Duration schemaCacheTtl) {}
