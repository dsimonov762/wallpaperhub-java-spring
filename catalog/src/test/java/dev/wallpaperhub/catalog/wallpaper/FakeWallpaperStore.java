package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.account.Author;
import dev.wallpaperhub.catalog.media.MediaAsset;
import dev.wallpaperhub.platform.problem.AppException;
import java.util.Collection;
import java.util.Date;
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
    public Optional<Document> publishPending(String assetId, MediaAsset asset, Date now) {
        Document found = pending(assetId);
        if (found == null) {
            return Optional.empty();
        }
        found.putAll(WallpaperDocuments.mediaFields(asset));
        return Optional.of(changed(found, "PUBLISHED", now));
    }

    @Override
    public Optional<Document> rejectPending(String assetId, Date now) {
        Document found = pending(assetId);
        return found == null ? Optional.empty() : Optional.of(changed(found, "REJECTED", now));
    }

    @Override
    public Optional<Document> update(
            String id, Long expectedVersion, Document set, Collection<String> unset, Date now) {
        Document found = wallpapers.get(id);
        if (found == null || (expectedVersion != null && found.getInteger("version") != expectedVersion.intValue())) {
            return Optional.empty();
        }
        found.putAll(set);
        unset.forEach(found::remove);
        return Optional.of(changed(found, found.getString("status"), now));
    }

    @Override
    public boolean delete(String id) {
        favorites.removeIf(favorite -> favorite.endsWith("/" + id));
        return wallpapers.remove(id) != null;
    }

    @Override
    public long refreshAuthor(Author author) {
        long changed = 0;
        for (Document wallpaper : wallpapers.values()) {
            Document stored = wallpaper.get("author", Document.class);
            if (stored.getString("id").equals(author.id())) {
                Document fresh = new Document("id", author.id())
                        .append("username", author.username())
                        .append("displayName", author.displayName())
                        .append("avatarUrl", author.avatarUrl());
                changed += fresh.equals(stored) ? 0 : 1;
                wallpaper.put("author", fresh);
            }
        }
        return changed;
    }

    @Override
    public long removeAllOf(String authorId, Date now) {
        long changed = 0;
        for (Document wallpaper : wallpapers.values()) {
            boolean theirs =
                    wallpaper.get("author", Document.class).getString("id").equals(authorId);
            if (theirs && !"REMOVED".equals(wallpaper.getString("status"))) {
                changed(wallpaper, "REMOVED", now);
                changed++;
            }
        }
        return changed;
    }

    private Document pending(String assetId) {
        return wallpapers.values().stream()
                .filter(d -> d.getString("assetId").equals(assetId) && "PENDING_MEDIA".equals(d.getString("status")))
                .findFirst()
                .orElse(null);
    }

    private static Document changed(Document wallpaper, String status, Date now) {
        wallpaper.append("status", status).append("updatedAt", now);
        wallpaper.append("version", wallpaper.getInteger("version") + 1);
        return wallpaper;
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
