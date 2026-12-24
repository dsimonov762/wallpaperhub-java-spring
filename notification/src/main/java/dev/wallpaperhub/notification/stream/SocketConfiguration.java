package dev.wallpaperhub.notification.stream;

import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.problem.Problems;
import dev.wallpaperhub.platform.security.PublicPaths;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextClosedEvent;
import tools.jackson.databind.json.JsonMapper;

/** The WebSocket flavor of the push channel: the handler, the handshake and the public path (see {@link SocketRegistration}). */
@Configuration(proxyBeanMethods = false)
class SocketConfiguration {

    /** Like the stream: a browser cannot send a token, so the handshake checks the ticket (README 4.4). */
    @Bean
    PublicPaths socketPublicPaths() {
        return new PublicPaths(SocketHandshake.PATH);
    }

    /** The scheduler is not a bean for the reason given at {@link StreamConfiguration#notificationStreams}. */
    @Bean(destroyMethod = "close")
    NotificationSockets notificationSockets(
            StreamProperties properties,
            ConnectionLeases leases,
            LiveChannel live,
            JsonMapper mapper,
            Messages messages,
            Clock clock,
            ConnectionGauge gauge) {
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1, runnable -> {
            Thread thread = new Thread(runnable, "socket-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        return new NotificationSockets(properties, leases, live, mapper, messages, clock, scheduler, gauge);
    }

    @Bean
    SocketHandshake socketHandshake(
            TicketStore tickets, NotificationSockets sockets, Problems problems, JsonMapper mapper) {
        return new SocketHandshake(tickets, sockets, problems, mapper);
    }

    /** Like the streams: a socket never ends by itself, so graceful shutdown would wait for it (see {@link StreamConfiguration}). */
    @Bean
    ApplicationListener<ContextClosedEvent> endSocketsOnShutdown(NotificationSockets sockets) {
        return event -> sockets.closeAll();
    }
}
