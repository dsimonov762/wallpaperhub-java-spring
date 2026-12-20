package dev.wallpaperhub.notification.preferences;

import dev.wallpaperhub.notification.account.UserDirectory;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.web.ETags;
import java.time.Clock;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** The notification preferences of a user: the defaults until he changes them, then what he stored. */
@Service
public class PreferencesService {

    private static final Logger LOG = LoggerFactory.getLogger(PreferencesService.class);

    private final PreferencesStore store;
    private final UserDirectory users;
    private final Clock clock;

    PreferencesService(PreferencesStore store, UserDirectory users, Clock clock) {
        this.store = store;
        this.users = users;
        this.clock = clock;
    }

    /**
     * What the user has stored; before that the defaults of the contract: e-mail, in-app and digest on, the language of the profile
     * ({@code en} when account does not answer or knows no such language), version 0.
     */
    public Preferences get(String userId) {
        Optional<Preferences> stored = store.find(userId);
        return stored.orElseGet(() -> new Preferences(profileLocale(userId), true, true, true, 0));
    }

    /** {@code 409 request.version-conflict} when {@code expectedVersion} is not the current one. */
    Preferences replace(String userId, PreferencesBody body, Long expectedVersion) {
        Preferences wanted = new Preferences(
                body.locale(),
                body.channels().email(),
                body.channels().inApp(),
                body.digest().enabled(),
                0);
        Optional<Preferences> stored = store.replace(userId, wanted, expectedVersion, clock.instant());
        return stored.orElseThrow(ETags::versionConflict);
    }

    private String profileLocale(String userId) {
        try {
            String locale = users.find(userId).locale();
            return Messages.LANGUAGES.contains(locale) ? locale : Messages.FALLBACK;
        } catch (AppException e) {
            // the preferences are readable without account: the language is the only thing it knows that is not here
            LOG.warn("the language of a profile is not known, using {}: {}", Messages.FALLBACK, e.getMessage());
            return Messages.FALLBACK;
        }
    }
}
