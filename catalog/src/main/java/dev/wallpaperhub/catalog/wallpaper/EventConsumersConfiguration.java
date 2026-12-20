package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.collection.CollectionService;
import dev.wallpaperhub.catalog.events.ConsumerProperties;
import dev.wallpaperhub.catalog.events.EventsProperties;
import dev.wallpaperhub.catalog.metrics.CatalogMetrics;
import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.SchemaById;
import dev.wallpaperhub.platform.kafka.consumer.ConsumedEvents;
import dev.wallpaperhub.platform.kafka.consumer.ConsumerSettings;
import dev.wallpaperhub.platform.kafka.consumer.EventHandler;
import dev.wallpaperhub.platform.kafka.consumer.RetryingConsumer;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/** The consumer side of README 5.6 (media and account events); it needs the broker and the registry, so {@code catalog.events.enabled=false} switches it off too. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
        prefix = "catalog",
        name = {"events.enabled", "consumer.enabled"},
        havingValue = "true",
        matchIfMissing = true)
class EventConsumersConfiguration {

    @Bean
    ConsumedEvents consumedEvents(StringRedisTemplate redis, ConsumerProperties properties) {
        return new ConsumedEvents(redis, "catalog", properties.dedupTtl());
    }

    @Bean
    MediaEventHandler mediaEventHandler(SchemaById schemas, ConsumedEvents consumed, WallpaperService wallpapers) {
        return new MediaEventHandler(schemas, consumed, wallpapers);
    }

    @Bean
    AccountEventHandler accountEventHandler(
            SchemaById schemas, ConsumedEvents consumed, WallpaperService wallpapers, CollectionService collections) {
        return new AccountEventHandler(schemas, consumed, wallpapers, collections::ownerDeleted);
    }

    /** The lag of the consumer goes to {@code kafka_consumer_lag{group,topic}} ({@link CatalogMetrics}). */
    @Bean
    RetryingConsumer catalogEventsConsumer(
            ConsumerProperties properties,
            EventsProperties events,
            MediaEventHandler media,
            AccountEventHandler account,
            EventPublisher publisher,
            Clock clock,
            CatalogMetrics metrics) {
        ConsumerSettings settings = new ConsumerSettings(
                events.bootstrapServers(),
                properties.groupId(),
                "catalog-events",
                CatalogEvents.TOPICS,
                properties.firstRetryDelay(),
                properties.secondRetryDelay(),
                events.sendTimeout());
        EventHandler handler = new CatalogEvents(media, account);
        return new RetryingConsumer(settings, handler, publisher, clock, metrics::consumerLag);
    }
}
