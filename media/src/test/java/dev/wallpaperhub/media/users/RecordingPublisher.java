package dev.wallpaperhub.media.users;

import dev.wallpaperhub.platform.kafka.EventPublisher;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import org.apache.kafka.common.KafkaException;

/** A broker for the tests of the consumer: it keeps what it was handed on, and can refuse. */
final class RecordingPublisher implements EventPublisher {

    /** One record that was handed to the producer. */
    @SuppressWarnings("ArrayRecordComponent") // a test double: the bytes are only read
    record Sent(String topic, String key, byte[] value, Map<String, String> headers) {}

    final List<Sent> sent = new ArrayList<>();
    boolean refuses;

    @Override
    public Future<?> send(String topic, String key, byte[] value, Map<String, String> headers) {
        if (refuses) {
            return CompletableFuture.failedFuture(new KafkaException("not enough replicas"));
        }
        sent.add(new Sent(topic, key, value, Map.copyOf(headers)));
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public void probe(String topic) {
        // not used by the tests
    }

    @Override
    public void close() {
        // nothing to close
    }
}
