package dev.wallpaperhub.notification.inbox;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** The inboxes in memory, for the tests of what is built on {@link InboxStore}. */
public class FakeInboxStore implements InboxStore {

    public final List<Notification> entries = new ArrayList<>();
    public final List<String> frames = new ArrayList<>();

    @Override
    public void create(Notification notification, String liveFrame) {
        entries.add(notification);
        frames.add(liveFrame);
    }

    @Override
    public Slice page(String userId, Boolean unread, boolean ascending, int page, int size) {
        List<Notification> mine = new ArrayList<>();
        for (Notification n : entries) {
            if (n.userId().equals(userId) && (unread == null || unread == !n.read())) {
                mine.add(n);
            }
        }
        mine.sort(Comparator.comparing(Notification::createdAt).thenComparing(Notification::id));
        if (!ascending) {
            Collections.reverse(mine);
        }
        int from = (int) Math.min((long) page * size, mine.size());
        int to = Math.min(from + size, mine.size());
        return new Slice(List.copyOf(mine.subList(from, to)), mine.size());
    }

    @Override
    public List<Notification> since(String userId, String afterId, int limit) {
        List<Notification> mine = page(userId, null, true, 0, Integer.MAX_VALUE).items();
        int at = -1;
        for (int i = 0; i < mine.size(); i++) {
            if (mine.get(i).id().equals(afterId)) {
                at = i;
            }
        }
        if (at < 0) {
            return mine.subList(Math.max(0, mine.size() - limit), mine.size());
        }
        return mine.subList(at + 1, Math.min(mine.size(), at + 1 + limit));
    }

    @Override
    public long deleteAll(String userId) {
        int before = entries.size();
        entries.removeIf(n -> n.userId().equals(userId));
        return (long) before - entries.size();
    }

    @Override
    public boolean markRead(String userId, String id, Instant now) {
        for (int i = 0; i < entries.size(); i++) {
            Notification n = entries.get(i);
            if (n.id().equals(id) && n.userId().equals(userId)) {
                Instant readAt = n.read() ? n.readAt() : now;
                Notification read = new Notification(
                        n.id(), n.userId(), n.type(), n.title(), n.body(), n.data(), true, readAt, n.createdAt());
                entries.set(i, read);
                return true;
            }
        }
        return false;
    }
}
