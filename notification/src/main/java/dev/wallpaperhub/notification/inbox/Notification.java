package dev.wallpaperhub.notification.inbox;

import java.time.Instant;
import java.util.Map;

/**
 * An inbox entry as it is stored ({@code notif:{id}}): the text is rendered in the language of the recipient when the entry is made.
 *
 * @param data references for deep links ({@code wallpaperId}, {@code assetId}, {@code decision}); which keys depends on the type
 * @param readAt {@code null} while unread
 */
public record Notification(
        String id,
        String userId,
        NotificationType type,
        String title,
        String body,
        Map<String, String> data,
        boolean read,
        Instant readAt,
        Instant createdAt) {}
