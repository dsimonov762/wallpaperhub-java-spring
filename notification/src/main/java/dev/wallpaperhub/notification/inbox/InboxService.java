package dev.wallpaperhub.notification.inbox;

import dev.wallpaperhub.platform.id.Ulid;
import dev.wallpaperhub.platform.problem.AppException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** The inbox of a user: what the endpoints read, and the one place that adds an entry (the events and the admin test come here). */
@Service
public class InboxService {

    private static final Pattern ID = Pattern.compile("ntf_[0-9A-HJKMNP-TV-Z]{26}");

    private final InboxStore store;
    private final JsonMapper mapper;
    private final Clock clock;

    public InboxService(InboxStore store, JsonMapper mapper, Clock clock) {
        this.store = store;
        this.mapper = mapper;
        this.clock = clock;
    }

    NotificationPageResponse list(String userId, Boolean unread, NotificationSort sort, int page, int size) {
        InboxStore.Slice slice = store.page(userId, unread, sort.ascending(), page, size);
        List<NotificationResponse> items =
                slice.items().stream().map(NotificationResponse::of).toList();
        int totalPages = (int) ((slice.total() + size - 1) / size);
        return new NotificationPageResponse(items, page, size, slice.total(), totalPages);
    }

    /** {@code 404 notification.not-found} for an id that is not in the user's inbox, whoever else's it is. */
    void markRead(String userId, String id) {
        if (!ID.matcher(id).matches() || !store.markRead(userId, id, clock.instant())) {
            throw AppException.notFound("notification.not-found");
        }
    }

    /** What a client missed after the entry {@code lastEventId} (see {@link InboxStore#since}), oldest first, ready to send. */
    public List<NotificationResponse> since(String userId, String lastEventId, int limit) {
        return store.since(userId, lastEventId, limit).stream()
                .map(NotificationResponse::of)
                .toList();
    }

    /** Removes the whole inbox of a user (the user was deleted); the number of entries that were in it. */
    public long deleteAllOf(String userId) {
        return store.deleteAll(userId);
    }

    /** Makes an unread entry for the user, and has it pushed to the user's open streams. */
    public NotificationResponse add(
            String userId, NotificationType type, String title, String body, Map<String, String> data) {
        // milliseconds, as Redis keeps them: the live frame and a replay of the entry must say the same time
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        Notification entry = new Notification(
                "ntf_" + Ulid.next(now), userId, type, title, body, Map.copyOf(data), false, null, now);
        NotificationResponse response = NotificationResponse.of(entry);
        store.create(entry, mapper.writeValueAsString(LiveFrame.of(response)));
        return response;
    }
}
