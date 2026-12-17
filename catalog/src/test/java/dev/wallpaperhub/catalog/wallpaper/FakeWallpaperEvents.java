package dev.wallpaperhub.catalog.wallpaper;

import java.util.ArrayList;
import java.util.List;
import org.bson.Document;

/** The events of a test: the ids of the wallpapers that were announced as published, in order. */
final class FakeWallpaperEvents implements WallpaperEvents {

    final List<String> published = new ArrayList<>();

    /** The documents that were announced as moderated, as they were after the decision. */
    final List<Document> moderated = new ArrayList<>();

    @Override
    public void published(Document wallpaper) {
        published.add(wallpaper.getString("_id"));
    }

    @Override
    public void moderated(Document wallpaper) {
        moderated.add(new Document(wallpaper));
    }
}
