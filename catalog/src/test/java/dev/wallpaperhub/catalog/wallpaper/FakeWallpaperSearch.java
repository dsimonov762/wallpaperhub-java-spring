package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.search.SearchHits;
import dev.wallpaperhub.catalog.search.SearchQuery;
import dev.wallpaperhub.catalog.search.SearchUnavailableException;
import dev.wallpaperhub.catalog.search.WallpaperSearch;
import java.util.ArrayList;
import java.util.List;

/** The index as a test sets it: it answers with {@link #hits}, or is {@link #down}; it remembers what it was asked. */
final class FakeWallpaperSearch implements WallpaperSearch {

    final List<SearchQuery> queries = new ArrayList<>();
    SearchHits hits = new SearchHits(List.of(), 0, List.of());
    boolean down;

    @Override
    public SearchHits search(SearchQuery query) {
        queries.add(query);
        if (down) {
            throw new SearchUnavailableException("down in the test");
        }
        return hits;
    }
}
