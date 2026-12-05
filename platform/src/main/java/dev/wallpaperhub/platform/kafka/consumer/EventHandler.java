package dev.wallpaperhub.platform.kafka.consumer;

/** What a service does with one event. */
@FunctionalInterface
public interface EventHandler {

    /**
     * Handles one event. Returning means "done": the offset is committed. Failures are sorted by the exception: {@link RetryableException} and
     * {@link PermanentException}; any other exception is treated as a bug of the handler and makes the consumer go back to its last commit and try again.
     *
     * @param topic the topic the event was first published to, never a retry topic
     * @param value the bytes of the record (Confluent wire format)
     * @param eventId the {@code event-id} header of the record, or null
     */
    void handle(String topic, byte[] value, String eventId);
}
