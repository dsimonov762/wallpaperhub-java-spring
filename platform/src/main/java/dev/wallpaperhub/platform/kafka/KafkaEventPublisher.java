package dev.wallpaperhub.platform.kafka;

import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;

/**
 * The idempotent producer of README 4.3: {@code acks=all}, so an acknowledged event is on every in-sync replica, and
 * {@code enable.idempotence=true}, so the producer's own retries neither duplicate nor reorder. The timeouts are bounded: a broker that
 * is gone fails the batch in {@code deliveryTimeout}, the relay then backs off and tries again; the row stays in the outbox.
 *
 * <p>The producer is created on first use, not at start-up: the service starts, and answers {@code /health/live}, while Kafka is
 * down, and the Kafka client resolves the bootstrap host name when it is constructed.
 */
public class KafkaEventPublisher implements EventPublisher {

    // W3C trace context only looks headers up by name, so get() is all the getter needs (keys() is deprecated)
    private static final TextMapGetter<Map<String, String>> HEADERS =
            (carrier, key) -> carrier == null ? null : carrier.get(key);

    private final Supplier<Producer<byte[], byte[]>> producers;
    private Producer<byte[], byte[]> producer;

    /** {@code clientId} names the producer in the broker's logs and metrics ({@code account-outbox-relay}, {@code media-events}). */
    public KafkaEventPublisher(String bootstrapServers, String clientId, Duration deliveryTimeout) {
        this(bootstrapServers, clientId, deliveryTimeout, deliveryTimeout.dividedBy(2));
    }

    /**
     * Like the constructor above, with the time of one request to the broker (and the longest {@code send()} blocks for metadata) set on
     * its own. A {@code deliveryTimeout} much longer than that lets the producer retry, with the same sequence number (the broker drops what
     * it already has), through a pause of the broker; at the end of the delivery timeout the producer drops the record although the
     * broker may still store it, and a caller that sends it again makes a duplicate.
     */
    public KafkaEventPublisher(
            String bootstrapServers, String clientId, Duration deliveryTimeout, Duration requestTimeout) {
        this(() -> new KafkaProducer<>(config(bootstrapServers, clientId, deliveryTimeout, requestTimeout)));
    }

    /** What the tests use: the producer comes from {@code producers}, on first use and again after {@link #close()}. */
    KafkaEventPublisher(Supplier<Producer<byte[], byte[]>> producers) {
        this.producers = producers;
    }

    static Properties config(
            String bootstrapServers, String clientId, Duration deliveryTimeout, Duration requestTimeout) {
        Properties props = new Properties();
        props.put(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(CommonClientConfigs.CLIENT_ID_CONFIG, clientId);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        props.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");
        props.put(ProducerConfig.ACKS_CONFIG, "all");
        props.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, Long.toString(deliveryTimeout.toMillis()));
        props.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, Long.toString(requestTimeout.toMillis()));
        props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, Long.toString(requestTimeout.toMillis()));
        props.put(ProducerConfig.LINGER_MS_CONFIG, "5"); // a batch of 100 events leaves in a few requests, not 100
        return props;
    }

    private synchronized Producer<byte[], byte[]> producer() {
        if (producer == null) {
            producer = producers.get();
        }
        return producer;
    }

    @Override
    public Future<?> send(String topic, String key, byte[] value, Map<String, String> headers) {
        ProducerRecord<byte[], byte[]> record =
                new ProducerRecord<>(topic, key == null ? null : key.getBytes(StandardCharsets.UTF_8), value);
        headers.forEach((name, header) -> record.headers().add(name, header.getBytes(StandardCharsets.UTF_8)));
        // The trace of the request that made the change (stored as the traceparent header) becomes the parent of the
        // producer
        // span that the OpenTelemetry Java agent opens inside send(): one trace from the HTTP request to the consumer.
        Context parent = W3CTraceContextPropagator.getInstance().extract(Context.root(), headers, HEADERS);
        try (Scope ignored = parent.makeCurrent()) {
            return producer().send(record);
        }
    }

    @Override
    public void probe(String topic) {
        producer().partitionsFor(topic); // throws when the broker does not answer within max.block.ms
    }

    @Override
    public synchronized void close() {
        if (producer != null) {
            producer.close(Duration.ofSeconds(5));
            producer = null;
        }
    }
}
