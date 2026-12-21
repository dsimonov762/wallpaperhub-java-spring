package dev.wallpaperhub.notification.events;

import dev.wallpaperhub.notification.account.UserDirectory;
import dev.wallpaperhub.notification.preferences.Preferences;
import dev.wallpaperhub.notification.preferences.PreferencesStore;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.problem.AppException;
import java.util.Locale;
import java.util.Optional;

/**
 * What an event needs to know of its recipient: the language of the text and whether the inbox wants it at all. What the user stored
 * in {@code prefs:{user}} wins; before that the language of the event (the registration carries one), and for an event without one
 * the profile in account.
 */
class Recipients {

    /** {@code locale} is one of {@link Messages#LANGUAGES}. */
    record Recipient(String locale, boolean inApp) {}

    private final PreferencesStore preferences;
    private final UserDirectory users;

    Recipients(PreferencesStore preferences, UserDirectory users) {
        this.preferences = preferences;
        this.users = users;
    }

    /**
     * @param eventLocale the language the event itself names, or {@code null}
     * @return the recipient, or {@code null} when account does not know the user any more (nobody to tell)
     * @throws AppException when account does not answer: the event is tried again later
     */
    Recipient of(String userId, String eventLocale) {
        Optional<Preferences> stored = preferences.find(userId);
        if (stored.isPresent()) {
            return new Recipient(language(stored.get().locale()), stored.get().inApp());
        }
        if (eventLocale != null) {
            return new Recipient(language(eventLocale), true);
        }
        try {
            return new Recipient(language(users.find(userId).locale()), true);
        } catch (AppException e) {
            if (e.status() == 404) {
                return null;
            }
            throw e;
        }
    }

    /** {@code de-DE} and {@code DE} are {@code de}; a language that has no bundle is {@code en}. */
    static String language(String locale) {
        if (locale == null) {
            return Messages.FALLBACK;
        }
        String lower = locale.toLowerCase(Locale.ROOT);
        int cut = lower.indexOf('-');
        String language = cut < 0 ? lower : lower.substring(0, cut);
        return Messages.LANGUAGES.contains(language) ? language : Messages.FALLBACK;
    }
}
