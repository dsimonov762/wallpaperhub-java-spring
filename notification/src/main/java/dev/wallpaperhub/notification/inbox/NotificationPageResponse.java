package dev.wallpaperhub.notification.inbox;

import java.util.List;

/** {@code NotificationPage} of notification.yaml: the pagination fields of README 5.2 and the items. */
public record NotificationPageResponse(
        List<NotificationResponse> items, int page, int size, long totalItems, int totalPages) {}
