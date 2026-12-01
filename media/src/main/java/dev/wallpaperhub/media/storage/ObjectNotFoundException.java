package dev.wallpaperhub.media.storage;

/** The storage answered, and there is no object under that key (not a storage failure: asking again will not help). */
public final class ObjectNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ObjectNotFoundException(String message) {
        super(message);
    }
}
