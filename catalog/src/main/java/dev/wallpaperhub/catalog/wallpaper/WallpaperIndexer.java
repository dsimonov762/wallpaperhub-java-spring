package dev.wallpaperhub.catalog.wallpaper;

/**
 * Keeps the search index in step with MongoDB (README 4.1: a published wallpaper is indexed). MongoDB has committed already when these
 * are called, and neither method throws or waits for Elasticsearch: the change reaches the index a moment later, and a change that
 * could not be written is tried again. What is lost anyway (a restart with changes waiting) is for the reconcile of C5c.
 */
interface WallpaperIndexer {

    /**
     * The wallpaper has changed in a way that the index shows (or has just been created, published, moderated or deleted): the index will
     * hold its current state afterwards, which is the document if it is {@code PUBLISHED} and nothing if it is anything else or gone.
     */
    void changed(String wallpaperId);

    /** The wallpapers of the author are {@code REMOVED}: the index will hold none of them. */
    void authorRemoved(String authorId);
}
