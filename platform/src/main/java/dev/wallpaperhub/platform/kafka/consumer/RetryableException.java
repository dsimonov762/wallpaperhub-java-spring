package dev.wallpaperhub.platform.kafka.consumer;

/** A failure that another try may fix (Redis, the registry, the database or a neighbour was away): the event goes to the next retry topic. */
public final class RetryableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public RetryableException(String message, Throwable cause) {
        super(message, cause);
    }
}
