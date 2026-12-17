package dev.wallpaperhub.catalog.search;

/**
 * Elasticsearch did not answer in time, refused, answered with something that is not usable, or its breaker is open: a search uses the
 * fallback, an index write is tried again later.
 */
public class SearchUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public SearchUnavailableException(String message) {
        super(message);
    }
}
