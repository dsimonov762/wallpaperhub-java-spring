package dev.wallpaperhub.notification.stream;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * Registers the handler at {@code /api/v1/notifications/ws}. Any origin may connect: the caller is proved by a ticket or a token in
 * the request, never by a cookie, so there is no ambient authority for another site to borrow (and the gateway changes the host).
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSocket
class SocketRegistration implements WebSocketConfigurer {

    private final NotificationSockets sockets;
    private final SocketHandshake handshake;

    SocketRegistration(NotificationSockets sockets, SocketHandshake handshake) {
        this.sockets = sockets;
        this.handshake = handshake;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(sockets, SocketHandshake.PATH)
                .addInterceptors(handshake)
                .setAllowedOriginPatterns("*");
    }
}
