package dev.wallpaperhub.platform.kafka.consumer;

/** A failure that no try can fix (the event itself is wrong): the event goes straight to the dead-letter topic. */
public final class PermanentException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public PermanentException(String message, Throwable cause) {
        super(message, cause);
    }
}
