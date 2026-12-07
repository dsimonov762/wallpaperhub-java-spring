package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.problem.AppException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.bson.Document;
import org.springframework.stereotype.Service;

/** What the catalog does with its wallpapers. */
@Service
class WallpaperService {

    static final int MAX_TAGS = 20;

    private final WallpaperStore store;

    WallpaperService(WallpaperStore store) {
        this.store = store;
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

    /** The body is valid here; saving it needs the media check of the next increment, so for now the answer is 501. */
    WallpaperView create(String callerId, CreateWallpaperRequest request) {
        List<String> tags = Optional.ofNullable(request.tags()).orElse(List.of());
        if (tags.size() > MAX_TAGS) {
            throw AppException.validation("wallpaper.too-many-tags", "max", MAX_TAGS);
        }
        throw AppException.notImplemented();
    }
}
