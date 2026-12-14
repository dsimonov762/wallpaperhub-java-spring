package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.events.ConsumerProperties;
import dev.wallpaperhub.catalog.events.EventsProperties;
import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.SchemaById;
import dev.wallpaperhub.platform.kafka.consumer.ConsumedEvents;
import dev.wallpaperhub.platform.kafka.consumer.ConsumerSettings;
import dev.wallpaperhub.platform.kafka.consumer.RetryingConsumer;
import java.time.Clock;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/** The consumer side of README 5.6 for the wallpapers; it needs the broker and the registry, so {@code catalog.events.enabled=false} switches it off too. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
        prefix = "catalog",
        name = {"events.enabled", "consumer.enabled"},
        havingValue = "true",
        matchIfMissing = true)
class MediaEventsConfiguration {

    @Bean
    ConsumedEvents consumedEvents(StringRedisTemplate redis, ConsumerProperties properties) {
        return new ConsumedEvents(redis, "catalog", properties.dedupTtl());
    }

    @Bean
    MediaEventHandler mediaEventHandler(SchemaById schemas, ConsumedEvents consumed, WallpaperService wallpapers) {
        return new MediaEventHandler(schemas, consumed, wallpapers);
    }

    /** No metrics yet (increment C7 adds {@code kafka_consumer_lag}): the lag is measured and told to nobody. */
    @Bean
    RetryingConsumer mediaEventsConsumer(
            ConsumerProperties properties,
            EventsProperties events,
            MediaEventHandler handler,
            EventPublisher publisher,
            Clock clock) {
        ConsumerSettings settings = new ConsumerSettings(
                events.bootstrapServers(),
                properties.groupId(),
                "catalog-media-events",
                List.of(MediaEventHandler.PROCESSED, MediaEventHandler.REJECTED),
                properties.firstRetryDelay(),
                properties.secondRetryDelay(),
                events.sendTimeout());
        return new RetryingConsumer(settings, handler, publisher, clock, (group, topic, messages) -> {});
    }
}
