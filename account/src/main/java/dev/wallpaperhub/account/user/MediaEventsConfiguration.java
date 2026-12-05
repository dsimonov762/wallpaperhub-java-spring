package dev.wallpaperhub.account.user;

import dev.wallpaperhub.account.outbox.OutboxRelayProperties;
import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.SchemaById;
import dev.wallpaperhub.platform.kafka.consumer.ConsumedEvents;
import dev.wallpaperhub.platform.kafka.consumer.ConsumerSettings;
import dev.wallpaperhub.platform.kafka.consumer.LagListener;
import dev.wallpaperhub.platform.kafka.consumer.RetryingConsumer;
import java.time.Clock;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * The consumer side of README 5.6 for account: it needs what the relay has (the broker, the registry, the publisher that hands events on to the retry topics),
 * so {@code outbox.relay.enabled=false} switches it off too.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MediaEventsProperties.class)
@ConditionalOnProperty(
        name = {"outbox.relay.enabled", "account.consumer.enabled"},
        havingValue = "true",
        matchIfMissing = true)
class MediaEventsConfiguration {

    @Bean
    ConsumedEvents consumedEvents(StringRedisTemplate redis, MediaEventsProperties properties) {
        return new ConsumedEvents(redis, "account", properties.dedupTtl());
    }

    @Bean
    MediaEventHandler mediaEventHandler(SchemaById schemas, ConsumedEvents consumed, UserService users) {
        return new MediaEventHandler(schemas, consumed, users);
    }

    @Bean
    RetryingConsumer mediaEventsConsumer(
            MediaEventsProperties properties,
            OutboxRelayProperties relay,
            MediaEventHandler handler,
            EventPublisher publisher,
            Clock clock) {
        ConsumerSettings settings = new ConsumerSettings(
                relay.bootstrapServers(),
                properties.groupId(),
                "account-media-events",
                List.of(MediaEventHandler.PROCESSED, MediaEventHandler.REJECTED),
                properties.firstRetryDelay(),
                properties.secondRetryDelay(),
                relay.sendTimeout());
        LagListener noMetricsYet = (group, topic, messages) -> {};
        return new RetryingConsumer(settings, handler, publisher, clock, noMetricsYet);
    }
}
