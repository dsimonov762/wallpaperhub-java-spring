package dev.wallpaperhub.media.pipeline;

import dev.wallpaperhub.media.MediaProperties;
import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.KafkaEventPublisher;
import dev.wallpaperhub.platform.kafka.SchemaLookup;
import dev.wallpaperhub.platform.kafka.SchemaRegistryClient;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** The producer side of README 5.6; {@code media.events.enabled=false} replaces all of it with {@link NoAssetEvents}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(EventsProperties.class)
class EventsConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "media.events", name = "enabled", havingValue = "true", matchIfMissing = true)
    SchemaRegistryClient schemaLookup(EventsProperties properties, Clock clock, JsonMapper mapper) {
        return new SchemaRegistryClient(properties.schemaRegistryUrl(), properties.schemaCacheTtl(), clock, mapper);
    }

    @Bean
    @ConditionalOnProperty(prefix = "media.events", name = "enabled", havingValue = "true", matchIfMissing = true)
    EventPublisher eventPublisher(EventsProperties properties) {
        return new KafkaEventPublisher(properties.bootstrapServers(), "media-events", properties.sendTimeout());
    }

    @Bean
    @ConditionalOnProperty(prefix = "media.events", name = "enabled", havingValue = "true", matchIfMissing = true)
    AssetEvents assetEvents(
            PipelineRepository repository,
            SchemaLookup schemas,
            EventPublisher publisher,
            @Qualifier("eventQueue") JobQueue retries,
            MediaProperties media,
            JsonMapper mapper,
            EventsProperties properties) {
        return new KafkaAssetEvents(repository, schemas, publisher, retries, media, mapper, properties.sendTimeout());
    }

    @Bean
    @ConditionalOnProperty(prefix = "media.events", name = "enabled", havingValue = "false")
    AssetEvents noAssetEvents() {
        return new NoAssetEvents();
    }
}
