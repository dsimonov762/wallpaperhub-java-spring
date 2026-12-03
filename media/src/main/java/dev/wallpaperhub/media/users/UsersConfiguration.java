package dev.wallpaperhub.media.users;

import dev.wallpaperhub.media.asset.OwnerAssets;
import dev.wallpaperhub.media.metrics.MediaMetrics;
import dev.wallpaperhub.media.pipeline.EventsProperties;
import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.SchemaById;
import java.time.Clock;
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

    @Bean
    ConsumedEvents consumedEvents(StringRedisTemplate redis, ConsumerProperties properties) {
        return new ConsumedEvents(redis, properties.dedupTtl());
    }

    @Bean
    UserDeletedHandler userDeletedHandler(SchemaById schemas, ConsumedEvents consumed, OwnerAssets assets) {
        return new UserDeletedHandler(schemas, consumed, assets);
    }

    @Bean
    UserDeletedConsumer userDeletedConsumer(
            ConsumerProperties properties,
            EventsProperties events,
            UserDeletedHandler handler,
            EventPublisher publisher,
            Clock clock,
            MediaMetrics metrics) {
        return new UserDeletedConsumer(properties, events, handler, publisher, clock, metrics);
    }
}
