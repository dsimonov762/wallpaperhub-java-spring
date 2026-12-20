package dev.wallpaperhub.notification.preferences;

/**
 * The preferences of a user as they are stored ({@code prefs:{user}}).
 *
 * @param locale {@code en}, {@code de} or {@code es}
 * @param version the ETag of {@code PUT /notification-preferences}; 0 for the defaults that nobody has changed
 */
public record Preferences(String locale, boolean email, boolean inApp, boolean digest, long version) {}
