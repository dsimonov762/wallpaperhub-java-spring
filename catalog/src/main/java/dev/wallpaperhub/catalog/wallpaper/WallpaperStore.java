package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.account.Author;
import dev.wallpaperhub.catalog.media.MediaAsset;
import java.util.Collection;
import java.util.Date;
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

    /**
     * media.asset.processed: the wallpaper of the asset, if it is still {@code PENDING_MEDIA}, becomes {@code PUBLISHED} and takes the
     * variants, size, palette and blurhash of the asset; its version goes up by one. A wallpaper in any other status, or none, is left
     * as it is, so a second delivery of the event changes nothing.
     *
     * @return the wallpaper as it is now, or empty when nothing changed
     */
    Optional<Document> publishPending(String assetId, MediaAsset asset, Date now);

    /** media.asset.rejected: the wallpaper of the asset, if it is still {@code PENDING_MEDIA}, becomes {@code REJECTED}. Same rules as above. */
    Optional<Document> rejectPending(String assetId, Date now);

    /**
     * Copies a new snapshot of an author into all the wallpapers of that author (one update, whatever their number). Only the
     * {@code author} object changes: it is not an edit of the wallpaper, so {@code updatedAt} and the version (the ETag) stay.
     * Returns how many wallpapers were different.
     */
    long refreshAuthor(Author author);

    /** Takes all the wallpapers of a deleted author out of every read: status {@code REMOVED}, version + 1. Returns how many changed. */
    long removeAllOf(String authorId, Date now);

    /**
     * Changes the editable fields of a wallpaper in one step: {@code set} are written, {@code unset} are removed, {@code updatedAt}
     * is {@code now} and the version goes up by one. With an {@code expectedVersion} the step only happens when the wallpaper still
     * has that version (the check and the write cannot be separated by another writer).
     *
     * @return the wallpaper as it is now, or empty when there is none with that id and version
     */
    Optional<Document> update(String id, Long expectedVersion, Document set, Collection<String> unset, Date now);

    /** Deletes the wallpaper and the favorites that point to it; the unique asset index no longer holds the asset. False when there was none. */
    boolean delete(String id);

    Slice list(WallpaperFilter filter, WallpaperSort sort, int page, int size);

    /** Which of these wallpapers the user favorited. */
    Set<String> favoritedBy(String userId, Collection<String> wallpaperIds);
}
