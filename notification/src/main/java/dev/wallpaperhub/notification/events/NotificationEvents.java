package dev.wallpaperhub.notification.events;

import static dev.wallpaperhub.platform.kafka.consumer.EventReader.text;

import dev.wallpaperhub.notification.inbox.InboxService;
import dev.wallpaperhub.notification.inbox.NotificationType;
import dev.wallpaperhub.notification.preferences.PreferencesStore;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.kafka.SchemaById;
import dev.wallpaperhub.platform.kafka.consumer.ConsumedEvents;
import dev.wallpaperhub.platform.kafka.consumer.EventHandler;
import dev.wallpaperhub.platform.kafka.consumer.EventReader;
import dev.wallpaperhub.platform.kafka.consumer.PermanentException;
import dev.wallpaperhub.platform.kafka.consumer.RetryableException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.avro.generic.GenericRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The one {@link EventHandler} of the consumer of notification (README 4.2, 6.5): it turns an event into an entry in the inbox of its
 * recipient, in the language of the recipient, or (for {@code account.user.deleted.v1}) removes what notification keeps of a user.
 *
 * <ul>
 *   <li>{@code account.user.registered.v1}: the welcome entry (the language of the event, unless the user chose one).
 *   <li>{@code catalog.wallpaper.published.v1}: to the author. {@code catalog.wallpaper.moderated.v1}: to the author, by decision.
 *   <li>{@code media.asset.rejected.v1}: to the owner, with the reason that belongs to the code.
 * </ul>
 *
 * The fields are read before the event id is claimed, so that a broken event is dead-lettered without a claim that would make its
 * replay a no-op. A user who switched the in-app channel off gets no entry; a user that account does not know any more gets none
 * either. Failures are sorted for the consumer: {@link RetryableException} (the registry, Redis or account failed) and {@link
 * PermanentException} (the event itself is wrong). The e-mail address of a registration is never logged.
 */
final class NotificationEvents implements EventHandler {

    static final String REGISTERED = "account.user.registered.v1";
    static final String DELETED = "account.user.deleted.v1";
    static final String PUBLISHED = "catalog.wallpaper.published.v1";
    static final String MODERATED = "catalog.wallpaper.moderated.v1";
    static final String REJECTED = "media.asset.rejected.v1";

    /** Every topic that notification consumes. */
    static final List<String> TOPICS = List.of(REGISTERED, DELETED, PUBLISHED, MODERATED, REJECTED);

    private static final Set<String> DECISIONS = Set.of("APPROVED", "REJECTED", "REMOVED");
    private static final Logger LOG = LoggerFactory.getLogger(NotificationEvents.class);

    /**
     * What an event comes to, read from it: who gets what. {@code eventLocale} is {@code null} when the event names none, {@code
     * reasonCode} when it has none (it is turned into a text in the language of the recipient).
     */
    private record Entry(
            String userId,
            NotificationType type,
            String key,
            String eventLocale,
            String title,
            String reasonCode,
            Map<String, String> data) {}

    private final EventReader reader;
    private final Recipients recipients;
    private final InboxService inbox;
    private final PreferencesStore preferences;
    private final Messages messages;

    NotificationEvents(
            SchemaById schemas,
            ConsumedEvents consumed,
            Recipients recipients,
            InboxService inbox,
            PreferencesStore preferences,
            Messages messages) {
        this.reader = new EventReader(schemas, consumed);
        this.recipients = recipients;
        this.inbox = inbox;
        this.preferences = preferences;
        this.messages = messages;
    }

    @Override
    public void handle(String topic, byte[] value, String eventIdHeader) {
        if (!TOPICS.contains(topic)) {
            throw new PermanentException(
                    "an event of a topic that notification does not consume: " + topic,
                    new IllegalArgumentException(topic));
        }
        GenericRecord event = reader.decode(value);
        String eventId = eventIdHeader != null ? eventIdHeader : text(event, "eventId");
        if (DELETED.equals(topic)) {
            String userId = text(event, "userId");
            once(eventId, topic, () -> deleteUser(eventId, userId));
        } else {
            Entry entry = entry(topic, event);
            once(eventId, topic, () -> deliver(eventId, entry));
        }
    }

    private void once(String eventId, String topic, Runnable work) {
        if (!reader.claim(eventId)) {
            LOG.info("event {} was handled already", eventId);
            return;
        }
        try {
            work.run();
        } catch (RuntimeException e) {
            reader.release(eventId);
            throw new RetryableException("the event " + eventId + " of " + topic + " could not be handled", e);
        }
    }

    private void deliver(String eventId, Entry entry) {
        Recipients.Recipient recipient = recipients.of(entry.userId(), entry.eventLocale());
        if (recipient == null) {
            LOG.info("event {}: account does not know user {}, no entry", eventId, entry.userId());
            return;
        }
        if (!recipient.inApp()) {
            LOG.info("event {}: user {} switched the in-app channel off, no entry", eventId, entry.userId());
            return;
        }
        String prefix = "notification." + entry.key() + ".inbox-";
        Map<String, Object> args = new LinkedHashMap<>();
        if (entry.title() != null) {
            args.put("title", entry.title());
        }
        if (entry.reasonCode() != null) {
            args.put("reason", reason(recipient.locale(), entry.reasonCode()));
        }
        String title = messages.text(recipient.locale(), prefix + "title", args);
        String body = messages.text(recipient.locale(), prefix + "body", args);
        var added = inbox.add(entry.userId(), entry.type(), title, body, entry.data());
        LOG.info("event {}: entry {} ({}) for user {}", eventId, added.id(), entry.type(), entry.userId());
    }

    /** The text of {@code media.reject-reason.<code>}; the one of {@code OTHER} for a code that has none. */
    private String reason(String locale, String code) {
        String key = "media.reject-reason." + code;
        return messages.text(locale, messages.has(key) ? key : "media.reject-reason.OTHER", Map.of());
    }

    private void deleteUser(String eventId, String userId) {
        long entries = inbox.deleteAllOf(userId);
        boolean stored = preferences.delete(userId);
        LOG.info("event {}: user {} deleted, {} entries removed, preferences: {}", eventId, userId, entries, stored);
    }

    private Entry entry(String topic, GenericRecord event) {
        return switch (topic) {
            case REGISTERED ->
                new Entry(
                        text(event, "userId"),
                        NotificationType.WELCOME,
                        "welcome",
                        text(event, "locale"),
                        null,
                        null,
                        Map.of());
            case PUBLISHED ->
                new Entry(
                        text(event, "authorId"),
                        NotificationType.WALLPAPER_PUBLISHED,
                        "wallpaper-published",
                        null,
                        text(event, "title"),
                        null,
                        Map.of("wallpaperId", text(event, "wallpaperId")));
            case MODERATED -> moderated(event);
            default -> rejected(event);
        };
    }

    private Entry welcome(GenericRecord event) {
        return new Entry(
                text(event, "userId"),
                NotificationType.WELCOME,
                "welcome",
                text(event, "locale"),
                null,
                null,
                Map.of());
    }

    private Entry published(GenericRecord event) {
        return new Entry(
                text(event, "authorId"),
                NotificationType.WALLPAPER_PUBLISHED,
                "wallpaper-published",
                null,
                text(event, "title"),
                null,
                Map.of("wallpaperId", text(event, "wallpaperId")));
    }

    private Entry moderated(GenericRecord event) {
        String decision = text(event, "decision");
        if (!DECISIONS.contains(decision)) {
            throw new PermanentException(
                    "a moderation decision that has no text: " + decision, new IllegalArgumentException(decision));
        }
        Map<String, String> data = new LinkedHashMap<>();
        data.put("wallpaperId", text(event, "wallpaperId"));
        data.put("decision", decision);
        return new Entry(
                text(event, "authorId"),
                NotificationType.WALLPAPER_MODERATED,
                "wallpaper-moderated." + decision,
                null,
                text(event, "title"),
                null,
                data);
    }

    private Entry rejected(GenericRecord event) {
        return new Entry(
                text(event, "ownerId"),
                NotificationType.ASSET_REJECTED,
                "asset-rejected",
                null,
                null,
                text(event, "reasonCode"),
                Map.of("assetId", text(event, "assetId")));
    }
}
