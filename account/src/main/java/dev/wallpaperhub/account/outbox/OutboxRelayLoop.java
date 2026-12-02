package dev.wallpaperhub.account.outbox;

import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.KafkaReadiness;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * The thread of the relay: a batch, then a wait, for as long as the service runs. After a batch that was full it goes on at once
 * (there is more); after an empty one it waits {@code pollInterval}; after a failure it waits longer each time, up to
 * {@code maxBackoff}, and starts again from {@code pollInterval} with the first batch that succeeds. Retries never end: the rows
 * stay in the outbox until Kafka takes them (README 4.3).
 *
 * <p>It also sets {@link KafkaReadiness}: the producer must have reached the broker once before the service says ready. The service
 * starts without Kafka, so a broker that is down at start-up shows as "not ready", and the first batches wait for it.
 */
public class OutboxRelayLoop implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(OutboxRelayLoop.class);
    /** Any topic of the service: it exists since kafka-init, and asking for its partitions needs a live broker. */
    private static final String PROBE_TOPIC = UserEvents.PROFILE_UPDATED_TOPIC;

    private final OutboxRelay relay;
    private final EventPublisher publisher;
    private final KafkaReadiness readiness;
    private final OutboxMetrics metrics;
    private final Duration pollInterval;
    private final Duration maxBackoff;
    private final int batchSize;
    private volatile boolean running;
    private Thread thread;

    public OutboxRelayLoop(
            OutboxRelay relay,
            EventPublisher publisher,
            KafkaReadiness readiness,
            OutboxMetrics metrics,
            OutboxRelayProperties properties) {
        this.relay = relay;
        this.publisher = publisher;
        this.readiness = readiness;
        this.metrics = metrics;
        this.pollInterval = properties.pollInterval();
        this.maxBackoff = properties.maxBackoff();
        this.batchSize = properties.batchSize();
    }

    /** Twice as long, never longer than {@code max}. */
    static Duration nextBackoff(Duration current, Duration max) {
        Duration doubled = current.multipliedBy(2);
        return doubled.compareTo(max) > 0 ? max : doubled;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        thread = Thread.ofPlatform().name("outbox-relay").daemon().start(this::run);
        LOG.info("outbox relay started (batch {}, poll {})", batchSize, pollInterval);
    }

    @Override
    public synchronized void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            thread = null;
        }
        publisher.close();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void run() {
        Duration backoff = pollInterval;
        while (running) {
            Duration wait = pollInterval;
            try {
                if (!readiness.reached()) {
                    publisher.probe(PROBE_TOPIC);
                    readiness.markReached();
                    LOG.info("outbox relay: Kafka reached");
                }
                OutboxRelay.BatchResult result = relay.publishBatch();
                if (result.published() > 0) {
                    readiness.markReached();
                }
                metrics.publishFailed(result.failed());
                if (result.failed() > 0) {
                    backoff = nextBackoff(backoff, maxBackoff);
                    wait = backoff;
                    LOG.warn(
                            "outbox relay: {} of {} events not published (broker or registry down: {}), next try in {}",
                            result.failed(),
                            result.selected(),
                            result.infrastructureDown(),
                            wait);
                } else {
                    backoff = pollInterval;
                    if (result.selected() >= batchSize) {
                        wait = Duration.ZERO; // a full batch: there is probably more
                    }
                }
            } catch (RuntimeException e) {
                if (!running) {
                    break;
                }
                // Kafka not reachable (probe), the database not reachable, or an interrupted batch: nothing is lost,
                // the rows wait
                backoff = nextBackoff(backoff, maxBackoff);
                wait = backoff;
                LOG.warn("outbox relay: batch failed ({}), next try in {}", OutboxRelay.describe(e), wait);
            }
            if (!wait.isZero()) {
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        LOG.info("outbox relay stopped");
    }
}
