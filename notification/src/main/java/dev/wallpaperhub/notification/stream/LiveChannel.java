package dev.wallpaperhub.notification.stream;

import java.util.function.Consumer;

/** {@code inbox:live:{user}}: the frames that {@code create-notification.lua} publishes for every new entry. */
public interface LiveChannel {

    /** An open subscription; closing it stops the frames. */
    interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    /** Calls {@code frames} with every JSON frame published for the user until the subscription is closed. */
    Subscription subscribe(String userId, Consumer<String> frames);
}
