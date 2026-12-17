package dev.wallpaperhub.catalog.wallpaper;

import org.bson.Document;

/** {@link WallpaperEvents} when {@code catalog.events.enabled=false}: nothing is published and the service does not need Kafka. */
class NoWallpaperEvents implements WallpaperEvents {

    @Override
    public void published(Document wallpaper) {}

    @Override
    public void moderated(Document wallpaper) {}
}
