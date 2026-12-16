package dev.wallpaperhub.catalog.wallpaper;

/** {@code FavoriteState} of catalog.yaml: what the caller's favorite of a wallpaper is after a change. */
public record FavoriteState(String wallpaperId, boolean favorited, int favoriteCount) {}
