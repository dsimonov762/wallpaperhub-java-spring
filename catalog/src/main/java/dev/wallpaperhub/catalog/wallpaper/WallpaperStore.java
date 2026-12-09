package dev.wallpaperhub.catalog.wallpaper;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.bson.Document;

/** Where the wallpapers are. A document is what the collection holds ({@code contracts/db-schema/mongo/catalog.json}). */
interface WallpaperStore {

    /** One page of the matching {@code PUBLISHED} wallpapers and the number of all of them. */
    record Slice(List<Document> items, long total) {}

    Optional<Document> find(String id);

    /**
     * Saves a new wallpaper.
     *
     * @throws dev.wallpaperhub.platform.problem.AppException {@code 409 wallpaper.asset-already-used} when a wallpaper exists for
     *     the asset: one asset, one wallpaper (the unique index {@code asset_uq} of the contract decides, not a check before)
     */
    void insert(Document wallpaper);

    Slice list(WallpaperFilter filter, WallpaperSort sort, int page, int size);

    /** Which of these wallpapers the user favorited. */
    Set<String> favoritedBy(String userId, Collection<String> wallpaperIds);
}
