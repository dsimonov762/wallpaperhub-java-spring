package dev.wallpaperhub.account.outbox;

import dev.wallpaperhub.platform.kafka.EventPublisher;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;

/** A broker for the relay tests: it keeps what it was given, and can refuse an event or be unreachable. */
final class FakePublisher implements EventPublisher {

    record Sent(String topic, String key, ByteBuffer value, Map<String, String> headers) {
        String eventId() {
            return headers.get("event-id");
        }
    }

    final List<Sent> sent = new ArrayList<>();
    /** event-id values whose acknowledgement is an error */
    final Set<String> rejected = new HashSet<>();
    /** {@code true}: send() throws, as the producer does when it cannot get metadata */
    volatile boolean unreachable;

    @Override
    public Future<?> send(String topic, String key, byte[] value, Map<String, String> headers) {
        if (unreachable) {
            throw new IllegalStateException("broker not reachable");
        }
        Sent record = new Sent(topic, key, ByteBuffer.wrap(value).asReadOnlyBuffer(), headers);
        sent.add(record);
        if (rejected.contains(record.eventId())) {
            return CompletableFuture.failedFuture(new IllegalStateException("rejected by the broker"));
        }
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public void probe(String topic) {
        if (unreachable) {
            throw new IllegalStateException("broker not reachable");
        }
    }

    @Override
    public void close() {}
}
