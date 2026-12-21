package dev.wallpaperhub.notification.stream;

import java.util.Optional;

/** The one-time tickets of {@code stream-ticket:{ticket}} (keys.yaml): what a browser trades for a connection. */
public interface TicketStore {

    /** A new ticket for the user; it works once and until the TTL is over. */
    String issue(String userId);

    /** The user of the ticket, and the ticket is gone: a second call with it finds nothing. */
    Optional<String> redeem(String ticket);
}
