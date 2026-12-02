package dev.wallpaperhub.platform.kafka;

import dev.wallpaperhub.platform.management.ReadinessCheck;

/**
 * The Kafka producer has reached the broker at least once (SERVICE-SPEC section 2). The relay thread sets it; the probe only reads
 * it. Like Redis, a broker that goes away later does not take the service out of rotation: writes go to the outbox and wait there
 * (chaos scenario kafka-paused).
 */
public class KafkaReadiness implements ReadinessCheck {

    private volatile boolean reached;

    public void markReached() {
        reached = true;
    }

    public boolean reached() {
        return reached;
    }

    @Override
    public String name() {
        return "kafka";
    }

    @Override
    public boolean ready() {
        return reached;
    }
}
