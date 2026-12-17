package dev.wallpaperhub.catalog.search;

/** Elasticsearch did not answer in time, refused, answered with something that is not a result, or its breaker is open: use the fallback. */
public class SearchUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public SearchUnavailableException(String message) {
        super(message);
    }
}
