package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.problem.AppException;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bson.Document;

/** A store in memory: the order and the filters are the real store's business (WallpaperStoreTest), not the service's. */
final class FakeWallpaperStore implements WallpaperStore {

    final Map<String, Document> wallpapers = new LinkedHashMap<>();
    final Set<String> favorites = new HashSet<>();

    void add(Document document) {
        wallpapers.put(document.getString("_id"), document);
    }

    @Override
    public void insert(Document document) {
        boolean used = wallpapers.values().stream()
                .anyMatch(d -> d.getString("assetId").equals(document.getString("assetId")));
        if (used) {
            throw AppException.conflict("wallpaper.asset-already-used");
        }
        add(document);
    }

    @Override
    public Optional<Document> find(String id) {
        return Optional.ofNullable(wallpapers.get(id));
    }

    @Override
    public Slice list(WallpaperFilter filter, WallpaperSort sort, int page, int size) {
        List<Document> all = wallpapers.values().stream()
                .filter(d -> "PUBLISHED".equals(d.getString("status")))
                .toList();
        int from = Math.min(page * size, all.size());
        int to = Math.min(from + size, all.size());
        return new Slice(all.subList(from, to), all.size());
    }

    @Override
    public Set<String> favoritedBy(String userId, Collection<String> wallpaperIds) {
        Set<String> found = new HashSet<>();
        for (String id : wallpaperIds) {
            if (favorites.contains(userId + "/" + id)) {
                found.add(id);
            }
        }
        return found;
    }
}
