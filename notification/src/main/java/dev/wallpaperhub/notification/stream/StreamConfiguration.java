package dev.wallpaperhub.notification.stream;

import dev.wallpaperhub.notification.inbox.InboxService;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.security.PublicPaths;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import tools.jackson.databind.json.JsonMapper;

/** The push channel: tickets, the connection limit, the live channel and the streams of this instance. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StreamProperties.class)
class StreamConfiguration {

    /** The stream is the one path that a browser reaches without a token: the controller checks the ticket (README 4.4). */
    @Bean
    PublicPaths streamPublicPaths() {
        return new PublicPaths(StreamController.STREAM_PATH);
    }

    @Bean
    TicketStore ticketStore(StringRedisTemplate redis, StreamProperties properties) {
        return new RedisTicketStore(redis, properties.ticketTtl());
    }

    @Bean
    ConnectionLeases connectionLeases(StringRedisTemplate redis) {
        return new RedisConnectionLeases(redis);
    }

    /** One subscription connection for all channels of this instance. */
    @Bean
    RedisMessageListenerContainer liveListenerContainer(RedisConnectionFactory connectionFactory) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        return container;
    }

    /** Spring Boot makes a container of its own as well (the failed start of the first CI run): the one above is the one used. */
    @Bean
    LiveChannel liveChannel(@Qualifier("liveListenerContainer") RedisMessageListenerContainer container) {
        return new RedisLiveChannel(container);
    }

    /**
     * Graceful shutdown waits for open requests, and a stream never ends by itself: the streams are completed when the context
     * starts to close (before that wait), else the container is killed after Docker's grace period with the leases still held.
     */
    @Bean
    ApplicationListener<ContextClosedEvent> endStreamsOnShutdown(NotificationStreams streams) {
        return event -> streams.closeAll();
    }

    /**
     * The scheduler of the heartbeats is not a bean on purpose: a bean of type {@code Executor} makes Spring Boot leave out its own
     * {@code applicationTaskExecutor}. It has two daemon threads and ends with the streams.
     */
    @Bean(destroyMethod = "close")
    NotificationStreams notificationStreams(
            StreamProperties properties,
            ConnectionLeases leases,
            LiveChannel live,
            InboxService inbox,
            JsonMapper mapper,
            Messages messages,
            Clock clock,
            ConnectionGauge gauge) {
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "stream-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        return new NotificationStreams(properties, leases, live, inbox, mapper, messages, clock, scheduler, gauge);
    }
}
