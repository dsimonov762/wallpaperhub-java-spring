package dev.wallpaperhub.platform.kafka.consumer;

/** Told how far behind the consumer is on a topic (about every 10 s); the service turns it into {@code kafka_consumer_lag}. */
@FunctionalInterface
public interface LagListener {

    void lag(String group, String topic, long messages);
}
