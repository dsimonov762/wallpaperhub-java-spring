package dev.wallpaperhub.platform.kafka.consumer;

import java.time.Duration;
import java.util.List;

/**
 * What {@link RetryingConsumer} needs to know.
 *
 * @param bootstrapServers the broker
 * @param groupId the consumer group; every instance of a service uses the same, so an event is handled by one of them
 * @param clientId the client id of the consumer and the name of its thread
 * @param topics the topics to read; for each of them {@code <topic>.retry.1} and {@code <topic>.retry.2} are read too and {@code <topic>.dlq} is written
 * @param firstRetryDelay how long an event waits in {@code <topic>.retry.1} before it is tried again
 * @param secondRetryDelay the same for {@code <topic>.retry.2}; after that it goes to {@code <topic>.dlq}
 * @param sendTimeout how long the hand-over of an event to a retry or dead-letter topic may take
 */
public record ConsumerSettings(
        String bootstrapServers,
        String groupId,
        String clientId,
        List<String> topics,
        Duration firstRetryDelay,
        Duration secondRetryDelay,
        Duration sendTimeout) {}
