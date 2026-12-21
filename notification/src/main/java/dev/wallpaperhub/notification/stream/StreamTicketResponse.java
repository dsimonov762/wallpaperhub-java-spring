package dev.wallpaperhub.notification.stream;

/** {@code StreamTicket} of notification.yaml. */
public record StreamTicketResponse(String ticket, int expiresInSeconds) {}
