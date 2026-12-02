package dev.wallpaperhub.platform.kafka;

import java.util.Map;
import java.util.concurrent.Future;

/** The broker, as the relay sees it: one record out, one acknowledgement back. */
public interface EventPublisher extends AutoCloseable {

    /**
     * Hands one record to the producer. The future completes when the broker has acknowledged it (all in-sync replicas) or has
     * failed for good. A broker that cannot be reached at all makes this throw instead, and the relay stops the batch there.
     */
    Future<?> send(String topic, String key, byte[] value, Map<String, String> headers);

    /** Returns when the broker has answered for {@code topic}, throws when it has not: readiness, and "is it back yet". */
    void probe(String topic);

    @Override
    void close();
}
