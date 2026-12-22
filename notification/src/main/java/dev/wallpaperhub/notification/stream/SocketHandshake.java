package dev.wallpaperhub.notification.stream;

import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.Language;
import dev.wallpaperhub.platform.problem.Problems;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.security.core.Authentication;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import tools.jackson.databind.json.JsonMapper;

/**
 * The part of {@code GET /notifications/ws} that is still plain HTTP: who the caller is (access token, else {@code ?ticket=}) and
 * the place in {@code conn:{user}}. A refusal is a problem+json response ({@code 401}, {@code 429}, {@code 503}) and no upgrade.
 * A request that does not ask for an upgrade is left to Spring, which answers {@code 400}, without taking a place; a place that was
 * taken and then not used (the handshake failed later) is given back in {@link #afterHandshake}.
 */
public class SocketHandshake implements HandshakeInterceptor {

    /** The path of the socket; a public path of the security chain, like the SSE stream. */
    static final String PATH = "/api/v1/notifications/ws";

    private static final String RESERVATION = "stream.reservation";
    private static final Logger LOG = LoggerFactory.getLogger(SocketHandshake.class);

    private record Reservation(String userId, String connectionId) {}

    private final TicketStore tickets;
    private final NotificationSockets sockets;
    private final Problems problems;
    private final JsonMapper mapper;

    public SocketHandshake(TicketStore tickets, NotificationSockets sockets, Problems problems, JsonMapper mapper) {
        this.tickets = tickets;
        this.sockets = sockets;
        this.problems = problems;
        this.mapper = mapper;
    }

    @Override
    public boolean beforeHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler handler,
            Map<String, Object> attributes)
            throws IOException {
        if (!(request instanceof ServletServerHttpRequest in) || !(response instanceof ServletServerHttpResponse out)) {
            return false;
        }
        HttpServletRequest http = in.getServletRequest();
        if (!"websocket".equalsIgnoreCase(http.getHeader("Upgrade"))) {
            return true;
        }
        try {
            Authentication authentication =
                    in.getPrincipal() instanceof Authentication known ? known : null;
            String userId = StreamCaller.resolve(tickets, authentication, http.getParameter("ticket"));
            String connectionId = sockets.reserve(userId);
            attributes.put(NotificationSockets.USER, userId);
            attributes.put(NotificationSockets.CONNECTION, connectionId);
            http.setAttribute(RESERVATION, new Reservation(userId, connectionId));
            return true;
        } catch (AppException e) {
            refuse(http, out.getServletResponse(), e);
        } catch (RuntimeException e) {
            // Redis does not answer (the ticket or the lease)
            LOG.warn("socket handshake failed: {}", e.getClass().getSimpleName());
            refuse(http, out.getServletResponse(), AppException.dependencyDown("redis"));
        }
        return false;
    }

    @Override
    public void afterHandshake(
            ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, Exception exception) {
        if (!(request instanceof ServletServerHttpRequest in) || !(response instanceof ServletServerHttpResponse out)) {
            return;
        }
        if (in.getServletRequest().getAttribute(RESERVATION) instanceof Reservation reservation) {
            int status = out.getServletResponse().getStatus();
            if (exception != null || status != HttpServletResponse.SC_SWITCHING_PROTOCOLS) {
                sockets.release(reservation.userId(), reservation.connectionId());
            }
        }
    }

    private void refuse(HttpServletRequest http, HttpServletResponse out, AppException e) throws IOException {
        if (e.status() == 401) {
            out.setHeader("WWW-Authenticate", "Bearer");
        }
        String lang = Language.of(http.getHeader("Accept-Language"));
        Map<String, Object> body = problems.body(http, e.status(), e.slug(), e.code(), e.args(), List.of(), lang);
        out.setStatus(e.status());
        out.setContentType("application/problem+json");
        out.setCharacterEncoding("UTF-8");
        out.setHeader("Content-Language", lang);
        out.getOutputStream().write(mapper.writeValueAsBytes(body));
    }
}
