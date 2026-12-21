package dev.wallpaperhub.notification.preferences;

import java.time.Instant;
import java.util.Optional;

/** Where the preferences live ({@code prefs:{user}} in Redis). */
public interface PreferencesStore {

    /** What the user has stored, or empty while he has never changed anything. */
    Optional<Preferences> find(String userId);

    /** Removes what the user has stored (the user was deleted); {@code true} when there was something. */
    boolean delete(String userId);

    /**
     * Replaces the preferences, and counts the version up.
     *
     * @param expectedVersion the version the caller saw (0 while nothing is stored), or {@code null} for any
     * @return the stored preferences, or empty when {@code expectedVersion} is not the current version
     */
    Optional<Preferences> replace(String userId, Preferences preferences, Long expectedVersion, Instant now);
}
