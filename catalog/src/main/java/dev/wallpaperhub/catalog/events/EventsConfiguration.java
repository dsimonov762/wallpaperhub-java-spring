package dev.wallpaperhub.catalog.events;

import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.KafkaEventPublisher;
import dev.wallpaperhub.platform.kafka.SchemaRegistryClient;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** The broker and the registry of README 5.6; {@code catalog.events.enabled=false} leaves all of it out. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({EventsProperties.class, ConsumerProperties.class})
@ConditionalOnProperty(prefix = "catalog.events", name = "enabled", havingValue = "true", matchIfMissing = true)
class EventsConfiguration {

    @Bean
    SchemaRegistryClient schemaLookup(EventsProperties properties, Clock clock, JsonMapper mapper) {
        return new SchemaRegistryClient(properties.schemaRegistryUrl(), properties.schemaCacheTtl(), clock, mapper);
    }

    /** Also what hands an event that failed over to the retry topics of the consumer. */
    @Bean
    EventPublisher eventPublisher(EventsProperties properties) {
        return new KafkaEventPublisher(properties.bootstrapServers(), "catalog-events", properties.sendTimeout());
    }
}
