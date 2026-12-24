package dev.wallpaperhub.notification.digest;

import java.util.function.Consumer;

/** The users that the digest considers: every user that notification knows of. */
public interface DigestRecipients {

    /** Calls {@code action} once for every user id, in no order; an exception of {@code action} stops the walk. */
    void forEach(Consumer<String> action);
}
