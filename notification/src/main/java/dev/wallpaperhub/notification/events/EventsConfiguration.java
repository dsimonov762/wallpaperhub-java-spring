package dev.wallpaperhub.notification.events;

import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.KafkaEventPublisher;
import dev.wallpaperhub.platform.kafka.SchemaRegistryClient;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** The broker and the registry of README 5.6; {@code notification.events.enabled=false} leaves all of it out. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({EventsProperties.class, ConsumerProperties.class})
@ConditionalOnProperty(prefix = "notification.events", name = "enabled", havingValue = "true", matchIfMissing = true)
class EventsConfiguration {

    @Bean
    SchemaRegistryClient schemaLookup(EventsProperties properties, Clock clock, JsonMapper mapper) {
        return new SchemaRegistryClient(properties.schemaRegistryUrl(), properties.schemaCacheTtl(), clock, mapper);
    }

    /** What hands an event that failed over to the retry topics of the consumer. */
    @Bean
    EventPublisher eventPublisher(EventsProperties properties) {
        return new KafkaEventPublisher(properties.bootstrapServers(), "notification-events", properties.sendTimeout());
    }
}
