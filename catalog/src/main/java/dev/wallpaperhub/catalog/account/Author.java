package dev.wallpaperhub.catalog.account;

/** The snapshot of a user that is stored with each wallpaper ({@code Author} of catalog.yaml); {@code avatarUrl} is null without an avatar. */
public record Author(String id, String username, String displayName, String avatarUrl) {}
