package dev.wallpaperhub.catalog.wallpaper;

/** {@link WallpaperIndexer} when {@code catalog.search.indexing.enabled=false}: the index is not written (the search still reads it). */
class NoWallpaperIndexer implements WallpaperIndexer {

    @Override
    public void changed(String wallpaperId) {}

    @Override
    public void authorRemoved(String authorId) {}
}
