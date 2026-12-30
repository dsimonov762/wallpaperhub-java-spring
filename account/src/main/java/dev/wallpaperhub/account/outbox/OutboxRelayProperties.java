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
 * @param sendTimeout the {@code request.timeout.ms} and {@code max.block.ms} of the producer: how long one request to the broker may take, and how long {@code send()} waits for metadata when the broker is away
 * @param deliveryTimeout the {@code delivery.timeout.ms} of the producer: how long it keeps trying (with the same sequence number) to get a record to the broker, through a pause or a restart of it; a batch waits 2 s longer for the acknowledgements. A record that the producer gives up on may still be stored by the broker, and the next attempt then sends it again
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
        @DefaultValue("5s") Duration sendTimeout,
        @DefaultValue("45s") Duration deliveryTimeout,
        @DefaultValue("30s") Duration maxBackoff,
        @DefaultValue("60s") Duration schemaCacheTtl) {}
