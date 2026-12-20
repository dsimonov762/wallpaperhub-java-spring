package dev.wallpaperhub.notification.inbox;

import java.time.Instant;
import java.util.Map;

/** {@code Notification} of notification.yaml. The recipient is not part of it: an entry is only ever shown to its recipient. */
public record NotificationResponse(
        String id,
        NotificationType type,
        String title,
        String body,
        Map<String, String> data,
        boolean read,
        Instant readAt,
        Instant createdAt) {

    static NotificationResponse of(Notification n) {
        return new NotificationResponse(
                n.id(), n.type(), n.title(), n.body(), n.data(), n.read(), n.readAt(), n.createdAt());
    }
}
