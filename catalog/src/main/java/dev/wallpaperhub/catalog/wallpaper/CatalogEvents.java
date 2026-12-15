package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.kafka.consumer.EventHandler;
import dev.wallpaperhub.platform.kafka.consumer.PermanentException;
import java.util.List;

/**
 * The one {@link EventHandler} of the consumer of catalog: it sends each topic to the handler of the service it comes from. One consumer
 * (one group member, one set of retry topics) reads all of them.
 */
final class CatalogEvents implements EventHandler {

    /** Every topic that catalog consumes. */
    static final List<String> TOPICS = List.of(
            MediaEventHandler.PROCESSED,
            MediaEventHandler.REJECTED,
            AccountEventHandler.PROFILE_UPDATED,
            AccountEventHandler.DELETED);

    private final MediaEventHandler media;
    private final AccountEventHandler account;

    CatalogEvents(MediaEventHandler media, AccountEventHandler account) {
        this.media = media;
        this.account = account;
    }

    @Override
    public void handle(String topic, byte[] value, String eventId) {
        if (topic.startsWith("media.")) {
            media.handle(topic, value, eventId);
        } else if (topic.startsWith("account.")) {
            account.handle(topic, value, eventId);
        } else {
            throw new PermanentException(
                    "an event of a topic that catalog does not consume: " + topic, new IllegalArgumentException(topic));
        }
    }
}
