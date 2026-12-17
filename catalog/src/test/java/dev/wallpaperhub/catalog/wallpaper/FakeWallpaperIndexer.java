package dev.wallpaperhub.catalog.wallpaper;

import java.util.ArrayList;
import java.util.List;

/** The indexer of a test: the ids of the wallpapers that were reported as changed and the authors that were reported as removed, in order. */
final class FakeWallpaperIndexer implements WallpaperIndexer {

    final List<String> changed = new ArrayList<>();
    final List<String> authors = new ArrayList<>();

    @Override
    public void changed(String wallpaperId) {
        changed.add(wallpaperId);
    }

    @Override
    public void authorRemoved(String authorId) {
        authors.add(authorId);
    }
}
