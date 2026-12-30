package dev.wallpaperhub.account.outbox;

import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.KafkaEventPublisher;
import dev.wallpaperhub.platform.kafka.KafkaReadiness;
import dev.wallpaperhub.platform.kafka.SchemaLookup;
import dev.wallpaperhub.platform.kafka.SchemaRegistryClient;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The relay and what it needs. {@code outbox.relay.enabled=false} removes all of it, including the Kafka readiness check: a service
 * without a relay does not wait for Kafka.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "outbox.relay", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(OutboxRelayProperties.class)
class OutboxRelayConfiguration {

    @Bean
    KafkaReadiness kafkaReadiness() {
        return new KafkaReadiness();
    }

    @Bean
    SchemaRegistryClient schemaLookup(OutboxRelayProperties properties, Clock clock, JsonMapper mapper) {
        return new SchemaRegistryClient(properties.schemaRegistryUrl(), properties.schemaCacheTtl(), clock, mapper);
    }

    @Bean
    EventPublisher eventPublisher(OutboxRelayProperties properties) {
        return new KafkaEventPublisher(
                properties.bootstrapServers(),
                "account-outbox-relay",
                properties.deliveryTimeout(),
                properties.sendTimeout());
    }

    @Bean
    OutboxMetrics outboxMetrics(JdbcClient jdbc, Clock clock) {
        return new OutboxMetrics(jdbc, clock);
    }

    @Bean
    OutboxRelay outboxRelay(
            JdbcClient jdbc,
            PlatformTransactionManager transactions,
            SchemaLookup schemas,
            EventPublisher publisher,
            JsonMapper mapper,
            OutboxRelayProperties properties) {
        return new OutboxRelay(
                jdbc,
                new TransactionTemplate(transactions),
                schemas,
                publisher,
                mapper,
                properties.batchSize(),
                properties.deliveryTimeout());
    }

    @Bean
    OutboxRelayLoop outboxRelayLoop(
            OutboxRelay relay,
            EventPublisher publisher,
            KafkaReadiness readiness,
            OutboxMetrics metrics,
            OutboxRelayProperties properties) {
        return new OutboxRelayLoop(relay, publisher, readiness, metrics, properties);
    }
}
