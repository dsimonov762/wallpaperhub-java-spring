package dev.wallpaperhub.notification.digest;

import java.util.List;

/** Where the wallpapers of the digest come from: catalog-service. */
public interface TrendingWallpapers {

    /**
     * The wallpapers that the week's digest shows, the most wanted first.
     *
     * @param count how many at most
     * @throws dev.wallpaperhub.platform.problem.AppException {@code 503 upstream.unavailable} when catalog does not answer
     */
    List<DigestItem> top(int count);
}
