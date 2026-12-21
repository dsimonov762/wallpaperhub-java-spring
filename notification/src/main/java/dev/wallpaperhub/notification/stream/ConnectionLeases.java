package dev.wallpaperhub.notification.stream;

/** The per-user limit of open connections, which has to hold over all instances: {@code conn:{user}} (keys.yaml). */
public interface ConnectionLeases {

    /** Takes a place for the connection; {@code false} when the user has {@code max} connections already. */
    boolean acquire(String userId, String connectionId, int max, long nowMillis, long leaseMillis);

    /** Prolongs the lease of a connection that is still open. */
    void renew(String userId, String connectionId, long nowMillis, long leaseMillis);

    /** Gives the place back. */
    void release(String userId, String connectionId);
}
