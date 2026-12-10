package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.account.Author;
import dev.wallpaperhub.catalog.account.AuthorLookup;
import dev.wallpaperhub.catalog.media.MediaAsset;
import dev.wallpaperhub.catalog.media.MediaClient;
import dev.wallpaperhub.platform.id.Ulid;
import dev.wallpaperhub.platform.problem.AppException;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.bson.Document;
import org.springframework.stereotype.Service;

/** What the catalog does with its wallpapers. */
@Service
class WallpaperService {

    static final int MAX_TAGS = 20;

    private final WallpaperStore store;
    private final MediaClient media;
    private final AuthorLookup authors;
    private final Clock clock;

    WallpaperService(WallpaperStore store, MediaClient media, AuthorLookup authors, Clock clock) {
        this.store = store;
        this.media = media;
        this.authors = authors;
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
        return WallpaperMapper.view(document, false);
    }
}
