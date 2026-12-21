package dev.wallpaperhub.notification.stream;

import dev.wallpaperhub.notification.security.Caller;
import dev.wallpaperhub.platform.problem.AppException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * {@code POST /notifications/stream-tickets} and {@code GET /notifications/stream} of notification.yaml. The stream is a public
 * path of the security chain (a browser cannot send a token): this controller decides who the caller is, by the access token if
 * there is one and else by the ticket, and answers {@code 401} otherwise.
 */
@RestController
@RequestMapping("/api/v1/notifications")
class StreamController {

    /** The path that is served without the bearer token filter's decision (see {@link StreamConfiguration}). */
    static final String STREAM_PATH = "/api/v1/notifications/stream";

    private final TicketStore tickets;
    private final NotificationStreams streams;
    private final StreamProperties properties;

    StreamController(TicketStore tickets, NotificationStreams streams, StreamProperties properties) {
        this.tickets = tickets;
        this.streams = streams;
        this.properties = properties;
    }

    @PostMapping("/stream-tickets")
    ResponseEntity<StreamTicketResponse> createTicket(Authentication authentication) {
        String ticket = tickets.issue(Caller.id(authentication));
        int ttl = (int) properties.ticketTtl().toSeconds();
        return ResponseEntity.status(HttpStatus.CREATED).body(new StreamTicketResponse(ticket, ttl));
    }

    @GetMapping("/stream")
    SseEmitter stream(
            Authentication authentication,
            @RequestParam(required = false) String ticket,
            @RequestHeader(name = "Last-Event-ID", required = false) String lastEventId,
            HttpServletRequest request,
            HttpServletResponse response) {
        String userId;
        try {
            userId = caller(authentication, ticket);
        } catch (AppException e) {
            response.setHeader("WWW-Authenticate", "Bearer");
            throw e;
        }
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
        String last = lastEventId == null || lastEventId.isBlank() ? null : lastEventId.trim();
        return streams.open(userId, last, request.getRequestURI());
    }

    private String caller(Authentication authentication, String ticket) {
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
