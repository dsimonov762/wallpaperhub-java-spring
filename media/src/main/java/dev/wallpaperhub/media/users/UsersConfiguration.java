package dev.wallpaperhub.media.users;

import dev.wallpaperhub.media.asset.OwnerAssets;
import dev.wallpaperhub.media.metrics.MediaMetrics;
import dev.wallpaperhub.media.pipeline.EventsProperties;
import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.SchemaById;
import dev.wallpaperhub.platform.kafka.consumer.ConsumedEvents;
import dev.wallpaperhub.platform.kafka.consumer.ConsumerSettings;
import dev.wallpaperhub.platform.kafka.consumer.EventHandler;
import dev.wallpaperhub.platform.kafka.consumer.RetryingConsumer;
import java.time.Clock;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/** The consumer side of README 5.6; it needs what the producer side has (the broker, the registry), so {@code media.events.enabled=false} switches it off too. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ConsumerProperties.class)
@ConditionalOnProperty(
        prefix = "media",
        name = {"events.enabled", "consumer.enabled"},
        havingValue = "true",
        matchIfMissing = true)
class UsersConfiguration {

    static final String USER_DELETED = "account.user.deleted.v1";

    @Bean
    ConsumedEvents consumedEvents(StringRedisTemplate redis, ConsumerProperties properties) {
        return new ConsumedEvents(redis, "media", properties.dedupTtl());
    }

    @Bean
    UserDeletedHandler userDeletedHandler(SchemaById schemas, ConsumedEvents consumed, OwnerAssets assets) {
        return new UserDeletedHandler(schemas, consumed, assets);
    }

    @Bean
    RetryingConsumer userDeletedConsumer(
            ConsumerProperties properties,
            EventsProperties events,
            UserDeletedHandler handler,
            EventPublisher publisher,
            Clock clock,
            MediaMetrics metrics) {
        ConsumerSettings settings = new ConsumerSettings(
                events.bootstrapServers(),
                properties.groupId(),
                "media-user-deleted",
                List.of(USER_DELETED),
                properties.firstRetryDelay(),
                properties.secondRetryDelay(),
                events.sendTimeout());
        EventHandler eventHandler = (topic, value, eventId) -> handler.handle(value, eventId);
        return new RetryingConsumer(settings, eventHandler, publisher, clock, metrics::consumerLag);
    }
}
