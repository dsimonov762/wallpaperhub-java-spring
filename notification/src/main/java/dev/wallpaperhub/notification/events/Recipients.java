package dev.wallpaperhub.notification.events;

import dev.wallpaperhub.notification.account.UserDirectory;
import dev.wallpaperhub.notification.account.UserInfo;
import dev.wallpaperhub.notification.preferences.Preferences;
import dev.wallpaperhub.notification.preferences.PreferencesStore;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.problem.AppException;
import java.util.Locale;
import java.util.Optional;

/**
 * What an event needs to know of its recipient: the language of the text, whether the inbox wants it and whether the e-mail channel
 * does. What the user stored in {@code prefs:{user}} wins; before that the language of the event (the registration carries one), and
 * for an event without one the profile in account. Account is asked only when something needs it: the language, or the address and
 * the name for an e-mail (a user who switched the e-mail channel off and has a language costs no call).
 */
public class Recipients {

    /**
     * @param locale one of {@link Messages#LANGUAGES}
     * @param email true when a mail is wanted: the channel is on and {@code user} is known
     * @param user the profile in account, {@code null} when it was not needed
     */
    record Recipient(String locale, boolean inApp, boolean email, UserInfo user) {}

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
        boolean inApp = stored.map(Preferences::inApp).orElse(true);
        boolean wantsEmail = stored.map(Preferences::email).orElse(true);
        String locale = stored.map(Preferences::locale).orElse(eventLocale);
        UserInfo user = null;
        if (wantsEmail || locale == null) {
            user = find(userId);
            if (user == null) {
                return null;
            }
        }
        if (locale == null) {
            locale = user.locale();
        }
        return new Recipient(language(locale), inApp, wantsEmail, user);
    }

    private UserInfo find(String userId) {
        try {
            return users.find(userId);
        } catch (AppException e) {
            if (e.status() == 404) {
                return null;
            }
            throw e;
        }
    }

    /** {@code de-DE} and {@code DE} are {@code de}; a language that has no bundle is {@code en}. */
    public static String language(String locale) {
        if (locale == null) {
            return Messages.FALLBACK;
        }
        String lower = locale.toLowerCase(Locale.ROOT);
        int cut = lower.indexOf('-');
        String language = cut < 0 ? lower : lower.substring(0, cut);
        return Messages.LANGUAGES.contains(language) ? language : Messages.FALLBACK;
    }
}
