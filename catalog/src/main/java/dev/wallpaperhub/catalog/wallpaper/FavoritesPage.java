package dev.wallpaperhub.catalog.wallpaper;

import java.util.List;

/** {@code FavoritesPage} of catalog.yaml: keyset paging, so there is no total; {@code nextCursor} is null on the last page. */
public record FavoritesPage(List<WallpaperResponse> items, int size, String nextCursor) {}
