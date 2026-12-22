package dev.wallpaperhub.notification.stream;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code notification.stream.*} in application.yml: the push channel of notification.yaml (README 4.4).
 *
 * @param heartbeat how often a connection gets a {@code heartbeat} event; the lease in {@code conn:{user}} is renewed with it
 * @param leaseTtl how long a connection counts for the limit if it is not renewed (a crashed instance frees its places by itself)
 * @param ticketTtl how long a ticket from {@code POST /notifications/stream-tickets} works
 * @param maxConnections how many connections a user may hold at the same time, over all instances
 * @param replayLimit how many entries a reconnect with {@code Last-Event-ID} gets at most
 */
@ConfigurationProperties("notification.stream")
public record StreamProperties(
        @DefaultValue("15s") Duration heartbeat,
        @DefaultValue("45s") Duration leaseTtl,
        @DefaultValue("30s") Duration ticketTtl,
        @DefaultValue("3") int maxConnections,
        @DefaultValue("100") int replayLimit) {}
