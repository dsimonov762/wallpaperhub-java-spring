package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.account.Author;
import dev.wallpaperhub.catalog.account.AuthorLookup;
import dev.wallpaperhub.catalog.media.MediaAsset;
import dev.wallpaperhub.catalog.media.MediaClient;
import dev.wallpaperhub.platform.id.Ulid;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.web.ETags;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** What the catalog does with its wallpapers. */
@Service
class WallpaperService {

    static final int MAX_TAGS = 20;

    /** The status that a decision of a moderator gives (catalog.yaml: {@code APPROVED} publishes, the others take it out). */
    private static final Map<String, String> MODERATED_STATUS =
            Map.of("APPROVED", "PUBLISHED", "REJECTED", "REJECTED", "REMOVED", "REMOVED");

    private static final Logger LOG = LoggerFactory.getLogger(WallpaperService.class);

    private final WallpaperStore store;
    private final MediaClient media;
    private final AuthorLookup authors;
    private final WallpaperEvents events;
    private final WallpaperIndexer indexer;
    private final Clock clock;

    WallpaperService(
            WallpaperStore store,
            MediaClient media,
            AuthorLookup authors,
            WallpaperEvents events,
            WallpaperIndexer indexer,
            Clock clock) {
        this.store = store;
        this.media = media;
        this.authors = authors;
        this.events = events;
        this.indexer = indexer;
        this.clock = clock;
    }

    /**
     * {@code PUBLISHED} wallpapers are visible to everyone; one in any other status only to its author and to moderators. For
     * everybody else it does not exist, which is why the answer is the same 404 as for an id that was never used.
     */
    WallpaperView get(String id, String callerId, boolean moderator) {
        Document document = visible(id, callerId, moderator);
        boolean favorited = !store.favoritedBy(callerId, List.of(id)).isEmpty();
        return WallpaperMapper.view(document, favorited);
    }

    private Document visible(String id, String callerId, boolean moderator) {
        Document document = store.find(id).orElseThrow(() -> AppException.notFound("wallpaper.not-found"));
        boolean published = "PUBLISHED".equals(document.getString("status"));
        if (!published && !isAuthor(document, callerId) && !moderator) {
            throw AppException.notFound("wallpaper.not-found");
        }
        return document;
    }

    private static boolean isAuthor(Document document, String callerId) {
        return callerId.equals(document.get("author", Document.class).getString("id"));
    }

    /** A wallpaper that the caller may change: visible to the caller (else 404), and his own or he is a moderator (else 403). */
    private Document editable(String id, String callerId, boolean moderator) {
        Document document = visible(id, callerId, moderator);
        if (!isAuthor(document, callerId) && !moderator) {
            throw AppException.forbidden("wallpaper.not-owner");
        }
        return document;
    }

    /**
     * {@code PUT /wallpapers/{id}}: title, description, tags and category become what the request says (a description or tags that are
     * left out are reset). Only the author or a moderator; with an {@code expectedVersion} only if the wallpaper still has it.
     */
    WallpaperView replace(
            String id, String callerId, boolean moderator, ReplaceWallpaperRequest request, Long expectedVersion) {
        editable(id, callerId, moderator);
        List<String> tags = tags(request.tags());
        Document set = new Document("title", request.title());
        set.append("tags", tags);
        set.append("category", request.category());
        List<String> unset = request.description() == null ? List.of("description") : List.of();
        if (request.description() != null) {
            set.append("description", request.description());
        }
        return updated(id, callerId, expectedVersion, set, unset);
    }

    /** {@code PATCH /wallpapers/{id}}: only the given fields change; a {@code description} of null clears it. Same rules as {@link #replace}. */
    WallpaperView patch(
            String id, String callerId, boolean moderator, PatchWallpaperRequest request, Long expectedVersion) {
        editable(id, callerId, moderator);
        Document set = new Document();
        List<String> unset = new ArrayList<>();
        if (request.getTitle() != null) {
            set.append("title", request.getTitle());
        }
        if (request.descriptionGiven()) {
            if (request.getDescription() == null) {
                unset.add("description");
            } else {
                set.append("description", request.getDescription());
            }
        }
        if (request.getTags() != null) {
            set.append("tags", tags(request.getTags()));
        }
        if (request.getCategory() != null) {
            set.append("category", request.getCategory());
        }
        return updated(id, callerId, expectedVersion, set, unset);
    }

    private WallpaperView updated(String id, String callerId, Long expectedVersion, Document set, List<String> unset) {
        Optional<Document> changed = store.update(id, expectedVersion, set, unset, Date.from(clock.instant()));
        if (changed.isEmpty()) {
            // deleted in the meantime, or another version: which one tells the 404 from the 409
            if (store.find(id).isEmpty()) {
                throw AppException.notFound("wallpaper.not-found");
            }
            throw ETags.versionConflict();
        }
        if (IndexedWallpapers.indexed(changed.get())) {
            indexer.changed(id);
        }
        boolean favorited = !store.favoritedBy(callerId, List.of(id)).isEmpty();
        return WallpaperMapper.view(changed.get(), favorited);
    }

    /**
     * {@code DELETE /wallpapers/{id}}: the wallpaper is gone and its asset is free for a new wallpaper. Only the author or a moderator.
     * A wallpaper that a moderator took down ({@code REMOVED}) cannot be deleted by its author, or he could post the same picture again
     * ({@code wallpaper.removed-by-moderation}); a {@code REJECTED} one can be, so that the asset serves a corrected submission.
     */
    void delete(String id, String callerId, boolean moderator) {
        Document document = editable(id, callerId, moderator);
        if ("REMOVED".equals(document.getString("status")) && !moderator) {
            throw AppException.conflict("wallpaper.removed-by-moderation");
        }
        if (!store.delete(id)) {
            throw AppException.notFound("wallpaper.not-found");
        }
        if (IndexedWallpapers.indexed(document)) {
            indexer.changed(id);
        }
    }

    /**
     * {@code POST /wallpapers/{id}/moderation}: a moderator (or admin) decides. {@code APPROVED} makes the wallpaper {@code PUBLISHED},
     * {@code REJECTED} and {@code REMOVED} give it that status; the author is told by {@code catalog.wallpaper.moderated.v1}. The
     * decision applies to a wallpaper in any status and does not wait for an {@code If-Match}; it raises the {@code version}.
     *
     * <ul>
     *   <li>Not a moderator is {@code 403}, also for an id that does not exist (the role is checked first), then {@code 404}.
     *   <li>The same decision with the same reason on a wallpaper that already has that status changes nothing and tells nobody again.
     *   <li>{@code APPROVED} needs the pictures: a wallpaper without variants (still {@code PENDING_MEDIA}, or its asset was rejected)
     *       would be published without an image, so it is a {@code 409} without a code (the contract has none for it).
     *   <li>A blank reason is no reason.
     * </ul>
     */
    WallpaperView moderate(String id, String moderatorId, boolean moderator, ModerationRequest request) {
        if (!moderator) {
            throw AppException.forbidden(null);
        }
        Document current = store.find(id).orElseThrow(() -> AppException.notFound("wallpaper.not-found"));
        String decision = request.decision();
        String reason = request.reason() == null || request.reason().isBlank() ? null : request.reason();
        String status = MODERATED_STATUS.get(decision);
        if (repeats(current, decision, reason, status)) {
            return view(current, moderatorId);
        }
        if ("APPROVED".equals(decision)
                && current.getList("variants", Document.class).isEmpty()) {
            throw new AppException(409, "conflict", null, Map.of());
        }
        Date now = Date.from(clock.instant());
        Document moderation = new Document("decision", decision)
                .append("reason", reason)
                .append("moderatorId", moderatorId)
                .append("decidedAt", now);
        Optional<Document> stored = store.moderate(id, status, moderation, now);
        Document changed = stored.orElseThrow(() -> AppException.notFound("wallpaper.not-found"));
        events.moderated(changed);
        indexer.changed(id);
        return view(changed, moderatorId);
    }

    private static boolean repeats(Document current, String decision, String reason, String status) {
        Document before = current.get("moderation", Document.class);
        return before != null
                && decision.equals(before.getString("decision"))
                && Objects.equals(reason, before.getString("reason"))
                && status.equals(current.getString("status"));
    }

    private WallpaperView view(Document document, String callerId) {
        boolean favorited =
                !store.favoritedBy(callerId, List.of(document.getString("_id"))).isEmpty();
        return WallpaperMapper.view(document, favorited);
    }

    /** More than 20 tags is refused ({@code wallpaper.too-many-tags}); a tag that is given twice counts once. */
    private static List<String> tags(List<String> given) {
        if (given != null && given.size() > MAX_TAGS) {
            throw AppException.validation("wallpaper.too-many-tags", "max", MAX_TAGS);
        }
        return given == null ? List.of() : List.copyOf(new LinkedHashSet<>(given));
    }

    WallpaperPageResponse list(String callerId, WallpaperFilter filter, WallpaperSort sort, int page, int size) {
        WallpaperStore.Slice slice = store.list(filter, sort, page, size);
        List<String> ids = slice.items().stream().map(d -> d.getString("_id")).toList();
        Set<String> favorites = store.favoritedBy(callerId, ids);
        List<WallpaperResponse> items = slice.items().stream()
                .map(d -> WallpaperMapper.response(d, favorites.contains(d.getString("_id"))))
                .toList();
        int totalPages = (int) ((slice.total() + size - 1) / size);
        return new WallpaperPageResponse(items, page, size, slice.total(), totalPages);
    }

    /**
     * Creates a wallpaper for an asset of the caller (README 4.1): more than 20 tags is refused; the asset must exist in media, be the
     * caller's, have been uploaded for a wallpaper and not be rejected; the author snapshot comes from account. One asset gives one
     * wallpaper: the unique index of the collection refuses a second one with {@code wallpaper.asset-already-used}.
     */
    WallpaperView create(String callerId, CreateWallpaperRequest request) {
        List<String> tags = tags(request.tags());
        MediaAsset asset = media.asset(request.assetId());
        if (!callerId.equalsIgnoreCase(asset.ownerId())) {
            throw AppException.forbidden("media.asset-not-owned");
        }
        if (!"WALLPAPER".equals(asset.purpose())) {
            throw AppException.conflict("media.asset-purpose-mismatch");
        }
        if (asset.rejected()) {
            throw AppException.conflict("media.asset-rejected");
        }
        if (asset.ready() && (asset.width() == null || asset.height() == null)) {
            // media says READY and has no size: media is broken, not the caller
            throw AppException.dependencyDown("media");
        }
        Author author = authors.find(callerId);
        Instant now = clock.instant();
        Document document = WallpaperDocuments.create("wp_" + Ulid.next(now), request, tags, asset, author, now);
        store.insert(document);
        if (!asset.ready() && !asset.rejected()) {
            document = settled(document, request.assetId());
        }
        if ("PUBLISHED".equals(document.getString("status"))) {
            events.published(document);
            indexer.changed(document.getString("_id"));
        }
        return WallpaperMapper.view(document, false);
    }

    /**
     * The event of media can overtake the wallpaper: the asset was still processing when it was read, and finished before the wallpaper
     * was saved, so the consumer found nothing to change. One more look after the insert closes that gap (the step is conditional,
     * so it cannot clash with the consumer). A media that does not answer now is not an error of the request: the wallpaper exists.
     */
    private Document settled(Document saved, String assetId) {
        try {
            MediaAsset now = media.asset(assetId);
            Instant at = clock.instant();
            if (now.ready() && now.width() != null && now.height() != null) {
                return store.publishPending(assetId, now, Date.from(at)).orElse(saved);
            }
            if (now.rejected()) {
                return store.rejectPending(assetId, Date.from(at)).orElse(saved);
            }
        } catch (RuntimeException e) {
            LOG.warn("the asset {} could not be looked at again after the wallpaper was saved", assetId, e);
        }
        return saved;
    }

    /** A new snapshot of an author (account.user.profile-updated): all the wallpapers of the author show it. Returns how many changed. */
    long authorChanged(Author author) {
        return store.refreshAuthor(author);
    }

    /**
     * An author was deleted (account.user.deleted): his wallpapers are {@code REMOVED} and the favorites that he gave are taken back
     * (the counts of the wallpapers go down). Returns how many wallpapers changed.
     */
    long authorDeleted(String authorId) {
        long removed = store.removeAllOf(authorId, Date.from(clock.instant()));
        long favorites = store.removeFavoritesOf(authorId);
        LOG.info("the user {} is gone: {} wallpapers removed, {} favorites taken back", authorId, removed, favorites);
        if (removed > 0) {
            indexer.authorRemoved(authorId);
        }
        return removed;
    }

    /**
     * {@code POST /wallpapers/{id}/favorite}: idempotent. The wallpaper must be visible to the caller (else 404, as everywhere); his
     * own, not yet published ones can be favorited too.
     */
    FavoriteState favorite(String id, String callerId, boolean moderator) {
        visible(id, callerId, moderator);
        store.addFavorite(callerId, id, Date.from(clock.instant()));
        return favoriteState(id, true);
    }

    /** {@code DELETE /wallpapers/{id}/favorite}: idempotent, same visibility rule as {@link #favorite}. */
    FavoriteState unfavorite(String id, String callerId, boolean moderator) {
        visible(id, callerId, moderator);
        store.removeFavorite(callerId, id);
        return favoriteState(id, false);
    }

    /** The count is read after the change, so it also shows what other users did in the meantime. */
    private FavoriteState favoriteState(String id, boolean favorited) {
        Document document = store.find(id).orElseThrow(() -> AppException.notFound("wallpaper.not-found"));
        int count = Math.max(0, ((Number) document.get("favoriteCount")).intValue());
        return new FavoriteState(id, favorited, count);
    }

    /**
     * {@code GET /users/me/favorites}: the caller's favorites, most recently favorited first, from the position of the cursor. Only
     * {@code PUBLISHED} wallpapers are shown: one that is gone, or no longer published (moderated, or the author is deleted), is
     * left out of its page, so a page can have fewer than {@code size} items and still have a {@code nextCursor}. A wallpaper that
     * becomes {@code PUBLISHED} again is back in the list at its old place.
     */
    FavoritesPage myFavorites(String callerId, int size, String cursor) {
        FavoritesWindow window = favoritesWindow(callerId, size, cursor);
        List<WallpaperResponse> items = new ArrayList<>();
        for (FavoriteEntry entry : window.entries()) {
            items.add(entry.wallpaper());
        }
        return new FavoritesPage(items, size, window.nextCursor());
    }

    /** A favorite that is shown, with the cursor of its row ({@code after} of the next page starts behind that row). */
    record FavoriteEntry(WallpaperResponse wallpaper, String cursor) {}

    /** One page of favorites as {@link #myFavorites} reads it; {@code nextCursor} is null on the last page. */
    record FavoritesWindow(List<FavoriteEntry> entries, String nextCursor) {}

    /** The page of {@link #myFavorites} with a cursor for every item (the GraphQL edges need them). */
    FavoritesWindow favoritesWindow(String callerId, int size, String cursor) {
        FavoriteCursor after = cursor == null ? null : FavoriteCursor.decode(cursor, callerId);
        List<WallpaperStore.Favorite> rows = store.favoritesOf(callerId, after, size + 1);
        boolean more = rows.size() > size;
        List<WallpaperStore.Favorite> page = more ? rows.subList(0, size) : rows;
        List<String> wanted = new ArrayList<>();
        for (WallpaperStore.Favorite favorite : page) {
            wanted.add(favorite.wallpaperId());
        }
        Map<String, Document> found = store.findAll(wanted);
        List<FavoriteEntry> entries = new ArrayList<>();
        for (WallpaperStore.Favorite favorite : page) {
            Document document = found.get(favorite.wallpaperId());
            if (document != null && "PUBLISHED".equals(document.getString("status"))) {
                String own = FavoriteCursor.of(favorite).encode(callerId);
                entries.add(new FavoriteEntry(WallpaperMapper.response(document, true), own));
            }
        }
        String next = more ? FavoriteCursor.of(page.get(page.size() - 1)).encode(callerId) : null;
        return new FavoritesWindow(entries, next);
    }

    /** How many favorites the caller has: the rows, so wallpapers that are no longer shown count too. */
    long countFavorites(String callerId) {
        return store.countFavorites(callerId);
    }

    /** The wallpapers that the caller authored, in every status, newest first: the page has the shape of {@link #list}. */
    WallpaperPageResponse myWallpapers(String callerId, int page, int size) {
        WallpaperStore.Slice slice = store.listByAuthor(callerId, page, size);
        List<String> ids = slice.items().stream().map(d -> d.getString("_id")).toList();
        Set<String> favorites = store.favoritedBy(callerId, ids);
        List<WallpaperResponse> items = slice.items().stream()
                .map(d -> WallpaperMapper.response(d, favorites.contains(d.getString("_id"))))
                .toList();
        int totalPages = (int) ((slice.total() + size - 1) / size);
        return new WallpaperPageResponse(items, page, size, slice.total(), totalPages);
    }

    /**
     * media.asset.processed.v1 (README 4.1 step 7): the wallpaper of the asset, if it is waiting for media, becomes {@code PUBLISHED}.
     *
     * @return whether a wallpaper changed; false for an asset that has no wallpaper yet (the creation will see it READY) or whose
     *     wallpaper was changed already
     */
    boolean mediaProcessed(MediaAsset asset) {
        Optional<Document> published = store.publishPending(asset.id(), asset, Date.from(clock.instant()));
        if (published.isPresent()) {
            events.published(published.get());
            indexer.changed(published.get().getString("_id"));
        }
        return published.isPresent();
    }

    /** media.asset.rejected.v1: the wallpaper of the asset, if it is waiting for media, becomes {@code REJECTED}. Same return value. */
    boolean mediaRejected(String assetId) {
        return store.rejectPending(assetId, Date.from(clock.instant())).isPresent();
    }
}
