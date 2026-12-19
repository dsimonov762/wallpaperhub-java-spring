package dev.wallpaperhub.catalog.wallpaper;

/**
 * Counts the views of wallpapers (README 6.5: {@code cnt:view:{id}} and {@code hll:views:{id}}). Counting never fails and never makes a
 * read wait: whatever goes wrong with the counter is the counter's business, not the reader's.
 */
interface ViewCounter {

    /** Counts nothing ({@code catalog.counters.enabled=false}, and the tests that are not about counting). */
    ViewCounter NONE = (wallpaperId, viewerId) -> {};

    /** A view of a wallpaper by a user (the viewer is what the unique views count). */
    void record(String wallpaperId, String viewerId);
}
