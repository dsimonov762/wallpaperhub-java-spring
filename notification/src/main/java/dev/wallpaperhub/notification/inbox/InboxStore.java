package dev.wallpaperhub.notification.inbox;

import java.time.Instant;
import java.util.List;

/** Where the entries of the inboxes live (Redis, README 6.5). */
public interface InboxStore {

    /** One page of an inbox: the entries and how many there are in all. */
    record Slice(List<Notification> items, long total) {}

    /**
     * Stores an entry, puts it in the inbox and the unread index of its recipient, keeps the inbox at its newest entries, and hands
     * {@code liveFrame} to the open streams of the recipient, all in one step.
     */
    void create(Notification notification, String liveFrame);

    /**
     * One page of the inbox of a user, by creation time.
     *
     * @param unread {@code true}: only unread entries, {@code false}: only read ones, {@code null}: all
     * @param ascending oldest first
     */
    Slice page(String userId, Boolean unread, boolean ascending, int page, int size);

    /**
     * Removes the inbox of a user: every entry in it and both indexes. Doing it again changes nothing.
     *
     * @return how many entries were in the inbox
     */
    long deleteAll(String userId);

    /**
     * Marks an entry of the user as read (again: nothing changes). {@code false} when the user has no such entry.
     */
    boolean markRead(String userId, String id, Instant now);
}
