package dev.wallpaperhub.notification.preferences;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** The preferences in memory, with the same rules about versions as the Redis script. */
public class FakePreferencesStore implements PreferencesStore {

    public final Map<String, Preferences> stored = new HashMap<>();

    @Override
    public Optional<Preferences> find(String userId) {
        return Optional.ofNullable(stored.get(userId));
    }

    @Override
    public boolean delete(String userId) {
        return stored.remove(userId) != null;
    }

    @Override
    public Optional<Preferences> replace(String userId, Preferences p, Long expectedVersion, Instant now) {
        long current = stored.containsKey(userId) ? stored.get(userId).version() : 0;
        if (expectedVersion != null && expectedVersion != current) {
            return Optional.empty();
        }
        Preferences next = new Preferences(p.locale(), p.email(), p.inApp(), p.digest(), current + 1);
        stored.put(userId, next);
        return Optional.of(next);
    }
}
