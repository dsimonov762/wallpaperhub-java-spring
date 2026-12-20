package dev.wallpaperhub.notification.preferences;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * {@code NotificationPreferences} of notification.yaml, as the body of the {@code PUT} and of the answers. Every part is required, and
 * so is every flag: the {@code PUT} replaces all of it.
 */
public record PreferencesBody(
        @NotNull @Pattern(regexp = "en|de|es") String locale,
        @NotNull @Valid Channels channels,
        @NotNull @Valid Digest digest) {

    public record Channels(@NotNull Boolean email, @NotNull Boolean inApp) {}

    public record Digest(@NotNull Boolean enabled) {}

    static PreferencesBody of(Preferences p) {
        return new PreferencesBody(p.locale(), new Channels(p.email(), p.inApp()), new Digest(p.digest()));
    }
}
