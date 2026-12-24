package dev.wallpaperhub.notification.digest;

import java.util.function.Consumer;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * The users of notification are the ones that have a key of their own: {@code inbox:{user}} (every user gets a welcome entry, so
 * everyone that registered with the in-app channel on has one) and {@code prefs:{user}} (a user who changed his preferences). keys.yaml
 * has no set of all users and {@code contracts/} cannot get one here, so the walk is a {@code SCAN} of both patterns, which does not
 * block Redis; the keys {@code inbox:unread:{user}} are skipped, and a user that has both keys is visited once (by his inbox). A user
 * who has neither (the in-app channel was off from the start and he never changed anything) gets no digest: the known gap.
 */
public class RedisDigestRecipients implements DigestRecipients {

    private static final int BATCH = 500;
    private static final String INBOX = "inbox:";
    private static final String PREFS = "prefs:";

    private final StringRedisTemplate redis;

    public RedisDigestRecipients(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public void forEach(Consumer<String> action) {
        ScanOptions inboxes =
                ScanOptions.scanOptions().match(INBOX + "*").count(BATCH).build();
        try (Cursor<String> keys = redis.scan(inboxes)) {
            while (keys.hasNext()) {
                String user = user(keys.next(), INBOX);
                if (user != null) {
                    action.accept(user);
                }
            }
        }
        ScanOptions preferences =
                ScanOptions.scanOptions().match(PREFS + "*").count(BATCH).build();
        try (Cursor<String> keys = redis.scan(preferences)) {
            while (keys.hasNext()) {
                String user = user(keys.next(), PREFS);
                if (user != null && !Boolean.TRUE.equals(redis.hasKey(INBOX + user))) {
                    action.accept(user);
                }
            }
        }
    }

    /** The user id of a key, or {@code null} for a key of another shape ({@code inbox:unread:{user}}). */
    static String user(String key, String prefix) {
        String user = key.substring(prefix.length());
        return user.isEmpty() || user.indexOf(':') >= 0 ? null : user;
    }
}
