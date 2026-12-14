package dev.wallpaperhub.catalog.events;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code catalog.events.*} in application.yml: the broker and Schema Registry, for what catalog consumes and, from the next increment, publishes. The two
 * addresses come from {@code KAFKA_BOOTSTRAP_SERVERS} and {@code SCHEMA_REGISTRY_URL}.
 *
 * @param enabled with {@code false} catalog neither reads nor writes events and does not need Kafka
 * @param sendTimeout how long the hand-over of an event to the broker (a retry or dead-letter topic) may take
 * @param schemaCacheTtl how long a schema from Schema Registry is used before it is asked again
 */
@ConfigurationProperties("catalog.events")
public record EventsProperties(
        @DefaultValue("true") boolean enabled,
        String bootstrapServers,
        String schemaRegistryUrl,
        @DefaultValue("5s") Duration sendTimeout,
        @DefaultValue("60s") Duration schemaCacheTtl) {}
