package dev.wallpaperhub.notification.admin;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * {@code TestNotificationRequest} of notification.yaml.
 *
 * @param userId the recipient; the caller when left out
 * @param message the text of the notification; {@code Test notification} when left out
 */
public record TestNotificationRequest(
        @Pattern(regexp = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        String userId,

        @Size(min = 1, max = 200) String message) {

    static final String DEFAULT_MESSAGE = "Test notification";
}
