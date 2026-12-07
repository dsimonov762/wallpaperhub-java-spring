package dev.wallpaperhub.catalog.wallpaper;

/** {@code Author} of catalog.yaml: the snapshot stored with the wallpaper. */
public record AuthorResponse(String id, String username, String displayName, String avatarUrl) {}
