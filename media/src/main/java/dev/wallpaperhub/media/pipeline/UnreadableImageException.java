package dev.wallpaperhub.media.pipeline;

/** The image tool refused the file: it is not an image it can read, however often it is tried. (A tool that cannot run is another failure.) */
final class UnreadableImageException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    UnreadableImageException(String message) {
        super(message);
    }
}
