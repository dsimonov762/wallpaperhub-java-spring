package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.events.EventsProperties;
import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.SchemaLookup;
import java.util.concurrent.Executor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The producer side of README 5.6 for the wallpapers; {@code catalog.events.enabled=false} replaces all of it with {@link NoWallpaperEvents}. */
@Configuration(proxyBeanMethods = false)
class WallpaperEventsConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "catalog.events", name = "enabled", havingValue = "true", matchIfMissing = true)
    WallpaperEvents wallpaperEvents(SchemaLookup schemas, EventPublisher publisher, EventsProperties properties) {
        Executor executor =
                task -> Thread.ofVirtual().name("catalog-published-event").start(task);
        return new KafkaWallpaperEvents(schemas, publisher, properties.sendTimeout(), executor);
    }

    @Bean
    @ConditionalOnProperty(prefix = "catalog.events", name = "enabled", havingValue = "false")
    WallpaperEvents noWallpaperEvents() {
        return new NoWallpaperEvents();
    }
}
