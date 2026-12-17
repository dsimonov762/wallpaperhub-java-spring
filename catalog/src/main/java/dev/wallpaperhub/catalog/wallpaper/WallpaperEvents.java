package dev.wallpaperhub.catalog.wallpaper;

import org.bson.Document;

/**
 * The Kafka events of a wallpaper (README 5.6): {@code catalog.wallpaper.published.v1} when it has become {@code PUBLISHED}. Catalog
 * publishes directly after the commit and has no outbox (README 4.1), so this is best effort.
 */
interface WallpaperEvents {

    /**
     * The wallpaper has just been committed as {@code PUBLISHED}: tells Kafka. Never throws: the wallpaper is published whether or not
     * anybody hears about it.
     */
    void published(Document wallpaper);

    /**
     * A moderator has just decided on the wallpaper ({@code catalog.wallpaper.moderated.v1}): the document is the one after the change,
     * with its {@code moderation}. Never throws, like {@link #published}.
     */
    void moderated(Document wallpaper);
}
