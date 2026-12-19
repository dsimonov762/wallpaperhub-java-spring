package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.account.Author;
import dev.wallpaperhub.catalog.media.MediaAsset;
import dev.wallpaperhub.platform.problem.AppException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bson.Document;

/** A store in memory: the order and the filters are the real store's business (WallpaperStoreTest), not the service's. */
final class FakeWallpaperStore implements WallpaperStore {

    final Map<String, Document> wallpapers = new LinkedHashMap<>();
    /** The favorite rows, oldest first; {@link #favorite} gives each the next second and the next id, like a clock and ObjectIds do. */
    final List<UserFavorite> favorites = new ArrayList<>();

    private int rows;

    record UserFavorite(String userId, Favorite row) {

        boolean is(String user, String wallpaperId) {
            return userId.equals(user) && row.wallpaperId().equals(wallpaperId);
        }
    }

    /** What {@link #addViews} was last given, by id. */
    final Map<String, Long> addedViews = new LinkedHashMap<>();

    void add(Document document) {
        wallpapers.put(document.getString("_id"), document);
    }

    /** A favorite as it was in the database before the test (the counter of the wallpaper is not touched). */
    void favorite(String userId, String wallpaperId) {
        int n = ++rows;
        String rowId = String.format("%024x", n);
        Date at = Date.from(Instant.ofEpochMilli(1_000_000_000_000L + n * 1000L));
        favorites.add(new UserFavorite(userId, new Favorite(rowId, wallpaperId, at)));
    }

    private boolean favorited(String userId, String wallpaperId) {
        return favorites.stream().anyMatch(f -> f.is(userId, wallpaperId));
    }

    @Override
    public long addViews(Map<String, Long> views) {
        long changed = 0;
        for (Map.Entry<String, Long> entry : views.entrySet()) {
            Document document = wallpapers.get(entry.getKey());
            if (document != null) {
                Number current = document.get("viewCount", Number.class);
                document.put("viewCount", (current == null ? 0 : current.longValue()) + entry.getValue());
                addedViews.merge(entry.getKey(), entry.getValue(), Long::sum);
                changed++;
            }
        }
        return changed;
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
    public Optional<Document> moderate(String id, String status, Document moderation, Date now) {
        Document found = wallpapers.get(id);
        if (found == null) {
            return Optional.empty();
        }
        found.put("moderation", moderation);
        return Optional.of(changed(found, status, now));
    }

    @Override
    public boolean delete(String id) {
        favorites.removeIf(favorite -> favorite.row().wallpaperId().equals(id));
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
    public Slice listByAuthor(String authorId, int page, int size) {
        Comparator<Document> oldestFirst = Comparator.comparing(d -> d.get("createdAt", Date.class));
        Comparator<Document> newestFirst =
                oldestFirst.thenComparing(d -> d.getString("_id")).reversed();
        List<Document> all = wallpapers.values().stream()
                .filter(d -> authorId.equals(d.get("author", Document.class).getString("id")))
                .sorted(newestFirst)
                .toList();
        return slice(all, page, size);
    }

    @Override
    public long countFavorites(String userId) {
        return favorites.stream().filter(f -> f.userId().equals(userId)).count();
    }

    @Override
    public List<Document> publishedAfter(String afterId, int limit) {
        return wallpapers.values().stream()
                .filter(d -> "PUBLISHED".equals(d.getString("status")))
                .filter(d -> d.getString("_id").compareTo(afterId) > 0)
                .sorted(Comparator.comparing(d -> d.getString("_id")))
                .limit(limit)
                .toList();
    }

    /** Every word of the text is a word of the title, the description or a tag (no scores: the real order is WallpaperStoreTest's). */
    @Override
    public Slice searchText(String text, WallpaperFilter filter, int page, int size) {
        List<String> words = List.of(text.toLowerCase(Locale.ROOT).split("\\s+"));
        List<Document> all = wallpapers.values().stream()
                .filter(d -> matches(d, filter))
                .filter(d -> words.stream().anyMatch(word -> textOf(d).contains(word)))
                .toList();
        return slice(all, page, size);
    }

    @Override
    public Slice searchTitlePrefix(String text, WallpaperFilter filter, int page, int size) {
        List<String> words = List.of(text.toLowerCase(Locale.ROOT).split("\\s+"));
        List<Document> all = wallpapers.values().stream()
                .filter(d -> matches(d, filter))
                .filter(d -> words.stream().allMatch(word -> startsAWord(d.getString("title"), word)))
                .toList();
        return slice(all, page, size);
    }

    private static boolean matches(Document wallpaper, WallpaperFilter filter) {
        boolean category = filter.category() == null || filter.category().equals(wallpaper.getString("category"));
        List<String> tags = wallpaper.getList("tags", String.class);
        boolean tagged = filter.tags() == null || tags.containsAll(filter.tags());
        return "PUBLISHED".equals(wallpaper.getString("status")) && category && tagged;
    }

    private static String textOf(Document wallpaper) {
        String tags = String.join(" ", wallpaper.getList("tags", String.class));
        String all = wallpaper.getString("title") + " " + wallpaper.getString("description") + " " + tags;
        return all.toLowerCase(Locale.ROOT);
    }

    private static boolean startsAWord(String title, String prefix) {
        for (String word : title.toLowerCase(Locale.ROOT).split("\\s+", -1)) {
            if (word.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static Slice slice(List<Document> all, int page, int size) {
        int from = Math.min(page * size, all.size());
        int to = Math.min(from + size, all.size());
        return new Slice(all.subList(from, to), all.size());
    }

    @Override
    public Set<String> favoritedBy(String userId, Collection<String> wallpaperIds) {
        Set<String> found = new HashSet<>();
        for (String id : wallpaperIds) {
            if (favorited(userId, id)) {
                found.add(id);
            }
        }
        return found;
    }

    @Override
    public Map<String, Document> findAll(Collection<String> ids) {
        Map<String, Document> found = new HashMap<>();
        for (String id : ids) {
            if (wallpapers.containsKey(id)) {
                found.put(id, wallpapers.get(id));
            }
        }
        return found;
    }

    @Override
    public boolean addFavorite(String userId, String wallpaperId, Date now) {
        if (favorited(userId, wallpaperId) || !wallpapers.containsKey(wallpaperId)) {
            return false;
        }
        favorite(userId, wallpaperId);
        countChange(wallpaperId, 1);
        return true;
    }

    @Override
    public boolean removeFavorite(String userId, String wallpaperId) {
        boolean removed = favorites.removeIf(f -> f.is(userId, wallpaperId));
        if (removed) {
            countChange(wallpaperId, -1);
        }
        return removed;
    }

    @Override
    public long removeFavoritesOf(String userId) {
        List<UserFavorite> theirs = new ArrayList<>();
        for (UserFavorite favorite : favorites) {
            if (favorite.userId().equals(userId)) {
                theirs.add(favorite);
            }
        }
        for (UserFavorite favorite : theirs) {
            removeFavorite(userId, favorite.row().wallpaperId());
        }
        return theirs.size();
    }

    @Override
    public List<Favorite> favoritesOf(String userId, FavoriteCursor after, int limit) {
        Comparator<Favorite> oldestFirst = Comparator.comparing(Favorite::createdAt);
        Comparator<Favorite> newestFirst =
                oldestFirst.thenComparing(Favorite::id).reversed();
        Favorite position = after == null
                ? null
                : new Favorite(after.rowId(), null, Date.from(Instant.ofEpochMilli(after.createdAt())));
        return favorites.stream()
                .filter(f -> f.userId().equals(userId))
                .map(UserFavorite::row)
                .filter(row -> position == null || newestFirst.compare(row, position) > 0)
                .sorted(newestFirst)
                .limit(limit)
                .toList();
    }

    private void countChange(String wallpaperId, int by) {
        Document wallpaper = wallpapers.get(wallpaperId);
        if (wallpaper != null) {
            wallpaper.put("favoriteCount", Math.max(0, wallpaper.getInteger("favoriteCount") + by));
        }
    }
}
