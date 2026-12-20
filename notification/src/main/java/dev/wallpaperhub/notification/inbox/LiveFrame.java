package dev.wallpaperhub.notification.inbox;

/** {@code WebSocketFrame} of notification.yaml, which is also what is published on {@code inbox:live:{user}}: the event, its id and its data. */
public record LiveFrame(String event, String id, Object data) {

    static LiveFrame of(NotificationResponse notification) {
        return new LiveFrame("notification", notification.id(), notification);
    }
}
