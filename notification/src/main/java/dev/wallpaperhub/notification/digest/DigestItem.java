package dev.wallpaperhub.notification.digest;

/** One line of the digest: a wallpaper and who made it. */
public record DigestItem(String title, String author) {}
