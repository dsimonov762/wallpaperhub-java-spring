package dev.wallpaperhub.notification.stream;

import dev.wallpaperhub.notification.security.Caller;
import dev.wallpaperhub.platform.problem.AppException;
import java.util.Map;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;

/**
 * Who opens a stream, for SSE and WebSocket alike: the access token if there is one, else the one-time ticket. The two paths are
 * public paths of the security chain (a browser cannot send a token), so this decides, and the answer is {@code 401} otherwise.
 */
final class StreamCaller {

    private StreamCaller() {}

    /**
     * @param authentication what the security chain made of an access token, or {@code null} (or anonymous) without one
     * @param ticket the {@code ?ticket=} parameter, or {@code null}
     * @return the user id
     * @throws AppException {@code 401 unauthorized}, or {@code 401 stream.ticket-invalid} for a ticket that is unknown, used or over
     */
    static String resolve(TicketStore tickets, Authentication authentication, String ticket) {
        if (authentication != null && !(authentication instanceof AnonymousAuthenticationToken)) {
            return Caller.id(authentication);
        }
        if (ticket == null) {
            throw new AppException(401, "unauthorized", null, Map.of());
        }
        return tickets.redeem(ticket)
                .orElseThrow(() -> new AppException(401, "unauthorized", "stream.ticket-invalid", Map.of()));
    }
}
