package dev.wallpaperhub.catalog.wallpaper;

import static dev.wallpaperhub.catalog.wallpaper.EventReader.optionalText;
import static dev.wallpaperhub.catalog.wallpaper.EventReader.text;

import dev.wallpaperhub.catalog.account.Author;
import dev.wallpaperhub.platform.kafka.SchemaById;
import dev.wallpaperhub.platform.kafka.consumer.ConsumedEvents;
import dev.wallpaperhub.platform.kafka.consumer.EventHandler;
import dev.wallpaperhub.platform.kafka.consumer.PermanentException;
import dev.wallpaperhub.platform.kafka.consumer.RetryableException;
import org.apache.avro.generic.GenericRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What catalog does for one {@code account.user.profile-updated.v1} or {@code account.user.deleted.v1} (README 4.2): decode it, claim
 * its id so that a second delivery is skipped, and tell {@link WallpaperService}.
 *
 * <ul>
 *   <li>{@code profile-updated} is a full snapshot (not a delta): it replaces the {@code author} object of every wallpaper of the user,
 *       so applying it twice, or after a later one is lost, does no harm. A user without wallpapers changes nothing.
 *   <li>{@code user.deleted}: the wallpapers of the user become {@code REMOVED}, which takes them out of every read.
 * </ul>
 *
 * Failures are sorted for the consumer: {@link RetryableException} (the registry, Redis or the database failed) and {@link
 * PermanentException} (the event itself is wrong).
 */
class AccountEventHandler implements EventHandler {

    static final String PROFILE_UPDATED = "account.user.profile-updated.v1";
    static final String DELETED = "account.user.deleted.v1";

    private static final Logger LOG = LoggerFactory.getLogger(AccountEventHandler.class);

    private final EventReader reader;
    private final WallpaperService wallpapers;

    AccountEventHandler(SchemaById schemas, ConsumedEvents consumed, WallpaperService wallpapers) {
        this.reader = new EventReader(schemas, consumed);
        this.wallpapers = wallpapers;
    }

    @Override
    public void handle(String topic, byte[] value, String eventIdHeader) {
        boolean profile = PROFILE_UPDATED.equals(topic);
        if (!profile && !DELETED.equals(topic)) {
            throw new PermanentException(
                    "an event of a topic that catalog does not consume: " + topic, new IllegalArgumentException(topic));
        }
        GenericRecord event = reader.decode(value);
        String eventId = eventIdHeader != null ? eventIdHeader : text(event, "eventId");
        String userId = text(event, "userId");
        Author author = profile ? author(event, userId) : null;
        if (!reader.claim(eventId)) {
            LOG.info("event {} was handled already", eventId);
            return;
        }
        try {
            long changed = profile ? wallpapers.authorChanged(author) : wallpapers.authorDeleted(userId);
            LOG.info("event {} ({}): {} wallpapers changed", eventId, topic, changed);
        } catch (RuntimeException e) {
            reader.release(eventId);
            throw new RetryableException("the wallpapers of an author could not be changed", e);
        }
    }

    private static Author author(GenericRecord event, String userId) {
        return new Author(
                userId, text(event, "username"), text(event, "displayName"), optionalText(event, "avatarUrl"));
    }
}
