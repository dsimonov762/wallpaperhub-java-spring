package dev.wallpaperhub.catalog.search;

/** The search index, as far as the search endpoint needs it. */
public interface WallpaperSearch {

    /** @throws SearchUnavailableException when the index cannot answer; the caller uses its fallback */
    SearchHits search(SearchQuery query);
}
