package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.search.SearchUnavailableException;
import dev.wallpaperhub.catalog.search.WallpaperIndex;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The index of a test: remembers every request; can be {@link #down}, and can refuse the ids in {@link #refuse} once. */
final class FakeWallpaperIndex implements WallpaperIndex {

    final List<List<Change>> requests = new ArrayList<>();
    final List<String> authors = new ArrayList<>();
    final Set<String> refuse = new HashSet<>();
    boolean down;

    @Override
    public Set<String> apply(List<Change> changes) {
        if (down) {
            throw new SearchUnavailableException("down in the test");
        }
        requests.add(List.copyOf(changes));
        Set<String> again = new HashSet<>();
        for (Change change : changes) {
            if (refuse.remove(change.id())) {
                again.add(change.id());
            }
        }
        return again;
    }

    @Override
    public long deleteByAuthor(String authorId) {
        if (down) {
            throw new SearchUnavailableException("down in the test");
        }
        authors.add(authorId);
        return 1;
    }
}
