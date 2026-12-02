package dev.wallpaperhub.media.pipeline;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code media.events.*} in application.yml. The two addresses come from {@code KAFKA_BOOTSTRAP_SERVERS} and {@code SCHEMA_REGISTRY_URL}.
 *
 * @param enabled with {@code false} nothing is published and the service does not need Kafka
 * @param sendTimeout how long one event waits for the broker's acknowledgement, also the {@code delivery.timeout.ms} of the producer; a job is held up
 *     this long while Kafka is away, then the event goes to the retry queue
 * @param schemaCacheTtl how long a schema from Schema Registry is used before it is asked again
 * @param maxAttempts how often an event is tried (the first try and the retries every few seconds) before it goes to the dead-letter list
 */
@ConfigurationProperties("media.events")
public record EventsProperties(
        @DefaultValue("true") boolean enabled,
        String bootstrapServers,
        String schemaRegistryUrl,
        @DefaultValue("5s") Duration sendTimeout,
        @DefaultValue("60s") Duration schemaCacheTtl,
        @DefaultValue("120") int maxAttempts) {}
