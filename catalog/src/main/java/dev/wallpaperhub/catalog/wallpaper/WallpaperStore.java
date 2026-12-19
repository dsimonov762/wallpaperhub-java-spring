package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.account.Author;
import dev.wallpaperhub.catalog.media.MediaAsset;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bson.Document;

/** Where the wallpapers are. A document is what the collection holds ({@code contracts/db-schema/mongo/catalog.json}). */
interface WallpaperStore {

    /** One page of the matching {@code PUBLISHED} wallpapers and the number of all of them. */
    record Slice(List<Document> items, long total) {}

    /** A favorite as the favorites page needs it: {@code id} is the id of the row (24 hex characters), the order is (createdAt, id). */
    record Favorite(String id, String wallpaperId, Date createdAt) {}

    Optional<Document> find(String id);

    /** The wallpapers with these ids, in any status, by id; an id that has none is missing from the map. */
    Map<String, Document> findAll(Collection<String> ids);

    /**
     * The {@code PUBLISHED} wallpapers whose id is greater than {@code afterId} ("" for the first), in the order of their ids, at most
     * {@code limit}: the next page of a scan of all of them (the reconcile of the search index).
     */
    List<Document> publishedAfter(String afterId, int limit);

    /**
     * Adds views to the {@code viewCount} of wallpapers (the flush of the counters in Redis, {@link CounterFlush}), by id. It is not
     * an edit: {@code updatedAt} and the version (the ETag) stay. An id that has no wallpaper any more is ignored. Returns how many
     * wallpapers changed.
     */
    long addViews(Map<String, Long> views);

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

    /** One page of the wallpapers of an author in every status (the author's own view), newest first, and the number of all of them. */
    Slice listByAuthor(String authorId, int page, int size);

    /** Which of these wallpapers the user favorited. */
    Set<String> favoritedBy(String userId, Collection<String> wallpaperIds);

    /**
     * The degraded search, when Elasticsearch cannot answer: the MongoDB text index {@code text_fallback} (title, tags, description),
     * {@code PUBLISHED} only, with the category and tags as filters; best match first, then newest. No facets, no fuzziness.
     */
    Slice searchText(String text, WallpaperFilter filter, int page, int size);

    /** The degraded autocomplete: every word of the text starts a word of the title, newest first. */
    Slice searchTitlePrefix(String text, WallpaperFilter filter, int page, int size);

    /**
     * A moderator's decision: the new {@code status} and the {@code moderation} (decision, reason, moderator, time), the
     * {@code version} goes up by one. Empty if the wallpaper is gone. Unlike {@link #update} there is no expected version: the decision
     * of a moderator does not wait for an editor.
     */
    Optional<Document> moderate(String id, String status, Document moderation, Date now);

    /**
     * The user favorites the wallpaper: a row is added and the {@code favoriteCount} of the wallpaper goes up by one, but only if the
     * user had not favorited it before (the unique index {@code user_wallpaper_uq} decides, so two requests at once count once).
     *
     * @return whether the favorite is new; false when it existed, and when the wallpaper is gone (then no row is left)
     */
    boolean addFavorite(String userId, String wallpaperId, Date now);

    /** The user no longer favorites the wallpaper: the row goes, and the count goes down by one (never below 0) if there was one. */
    boolean removeFavorite(String userId, String wallpaperId);

    /** Takes all the favorites of a deleted user away and lowers the counts of their wallpapers. Returns how many there were. */
    long removeFavoritesOf(String userId);

    /** At most {@code limit} favorites of the user, the most recently favorited first, those after the cursor if there is one. */
    List<Favorite> favoritesOf(String userId, FavoriteCursor after, int limit);

    /** How many favorites the user has (rows, whatever the status of the wallpapers). */
    long countFavorites(String userId);
}
