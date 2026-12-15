package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.account.Author;
import dev.wallpaperhub.catalog.account.AuthorLookup;
import dev.wallpaperhub.catalog.media.MediaAsset;
import dev.wallpaperhub.catalog.media.MediaClient;
import dev.wallpaperhub.platform.id.Ulid;
import dev.wallpaperhub.platform.problem.AppException;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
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

    private static final Logger LOG = LoggerFactory.getLogger(WallpaperService.class);

    private final WallpaperStore store;
    private final MediaClient media;
    private final AuthorLookup authors;
    private final WallpaperEvents events;
    private final Clock clock;

    WallpaperService(
            WallpaperStore store, MediaClient media, AuthorLookup authors, WallpaperEvents events, Clock clock) {
        this.store = store;
        this.media = media;
        this.authors = authors;
        this.events = events;
        this.clock = clock;
    }

    /**
     * {@code PUBLISHED} wallpapers are visible to everyone; one in any other status only to its author and to moderators. For
     * everybody else it does not exist, which is why the answer is the same 404 as for an id that was never used.
     */
    WallpaperView get(String id, String callerId, boolean moderator) {
        Document document = store.find(id).orElseThrow(() -> AppException.notFound("wallpaper.not-found"));
        boolean published = "PUBLISHED".equals(document.getString("status"));
        boolean own = callerId.equals(document.get("author", Document.class).getString("id"));
        if (!published && !own && !moderator) {
            throw AppException.notFound("wallpaper.not-found");
        }
        boolean favorited = !store.favoritedBy(callerId, List.of(id)).isEmpty();
        return WallpaperMapper.view(document, favorited);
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
        if (request.tags() != null && request.tags().size() > MAX_TAGS) {
            throw AppException.validation("wallpaper.too-many-tags", "max", MAX_TAGS);
        }
        List<String> tags = request.tags() == null ? List.of() : List.copyOf(new LinkedHashSet<>(request.tags()));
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

    /** An author was deleted (account.user.deleted): his wallpapers are {@code REMOVED}. Returns how many changed. */
    long authorDeleted(String authorId) {
        return store.removeAllOf(authorId, Date.from(clock.instant()));
    }

    /**
     * media.asset.processed.v1 (README 4.1 step 7): the wallpaper of the asset, if it is waiting for media, becomes {@code PUBLISHED}.
     *
     * @return whether a wallpaper changed; false for an asset that has no wallpaper yet (the creation will see it READY) or whose
     *     wallpaper was changed already
     */
    boolean mediaProcessed(MediaAsset asset) {
        Optional<Document> published = store.publishPending(asset.id(), asset, Date.from(clock.instant()));
        published.ifPresent(events::published);
        return published.isPresent();
    }

    /** media.asset.rejected.v1: the wallpaper of the asset, if it is waiting for media, becomes {@code REJECTED}. Same return value. */
    boolean mediaRejected(String assetId) {
        return store.rejectPending(assetId, Date.from(clock.instant())).isPresent();
    }
}
