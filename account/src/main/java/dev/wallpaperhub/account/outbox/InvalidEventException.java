package dev.wallpaperhub.account.outbox;

/**
 * The payload of an outbox row does not fit the Avro schema registered for its topic. Retrying cannot help: the row stays
 * unpublished (and blocks the later events of its aggregate) until somebody fixes the row or the schema.
 */
public class InvalidEventException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public InvalidEventException(String message) {
        super(message);
    }

    /** With the cause kept for a stack trace; the message must still name fields only, never values. */
    public InvalidEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
