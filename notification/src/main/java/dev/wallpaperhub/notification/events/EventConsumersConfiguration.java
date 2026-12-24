package dev.wallpaperhub.notification.events;

import dev.wallpaperhub.notification.account.UserDirectory;
import dev.wallpaperhub.notification.inbox.InboxService;
import dev.wallpaperhub.notification.mail.MailComposer;
import dev.wallpaperhub.notification.mail.MailQueue;
import dev.wallpaperhub.notification.metrics.NotificationMetrics;
import dev.wallpaperhub.notification.preferences.PreferencesStore;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.SchemaById;
import dev.wallpaperhub.platform.kafka.consumer.ConsumedEvents;
import dev.wallpaperhub.platform.kafka.consumer.ConsumerSettings;
import dev.wallpaperhub.platform.kafka.consumer.RetryingConsumer;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * The consumer side of README 5.6; it needs the broker and the registry, so {@code notification.events.enabled=false} switches it off
 * too.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
        prefix = "notification",
        name = {"events.enabled", "consumer.enabled"},
        havingValue = "true",
        matchIfMissing = true)
class EventConsumersConfiguration {

    @Bean
    ConsumedEvents consumedEvents(StringRedisTemplate redis, ConsumerProperties properties) {
        return new ConsumedEvents(redis, "notification", properties.dedupTtl());
    }

    @Bean
    NotificationEvents notificationEvents(
            SchemaById schemas,
            ConsumedEvents consumed,
            PreferencesStore preferences,
            UserDirectory users,
            InboxService inbox,
            Messages messages,
            MailQueue mail,
            MailComposer composer) {
        Recipients recipients = new Recipients(preferences, users);
        return new NotificationEvents(schemas, consumed, recipients, inbox, preferences, messages, mail, composer);
    }

    /** The lag of the consumer is reported to {@link NotificationMetrics} ({@code kafka_consumer_lag}). */
    @Bean
    RetryingConsumer notificationEventsConsumer(
            ConsumerProperties properties,
            EventsProperties events,
            NotificationEvents handler,
            EventPublisher publisher,
            Clock clock,
            NotificationMetrics metrics) {
        ConsumerSettings settings = new ConsumerSettings(
                events.bootstrapServers(),
                properties.groupId(),
                "notification-events",
                NotificationEvents.TOPICS,
                properties.firstRetryDelay(),
                properties.secondRetryDelay(),
                events.sendTimeout());
        return new RetryingConsumer(settings, handler, publisher, clock, metrics::consumerLag);
    }
}
