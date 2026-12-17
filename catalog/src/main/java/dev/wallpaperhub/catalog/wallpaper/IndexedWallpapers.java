package dev.wallpaperhub.catalog.wallpaper;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import org.bson.Document;

/** The document of the search index for a wallpaper (the mapping {@code contracts/db-schema/elasticsearch/wallpapers-v1.json}, strict). */
final class IndexedWallpapers {

    private IndexedWallpapers() {}

    /** What the index holds for a {@code PUBLISHED} wallpaper; the same fields as the seed puts in. A missing description is left out. */
    static Map<String, Object> document(Document wallpaper) {
        Map<String, Object> indexed = new LinkedHashMap<>();
        indexed.put("title", wallpaper.getString("title"));
        if (wallpaper.getString("description") != null) {
            indexed.put("description", wallpaper.getString("description"));
        }
        indexed.put("tags", wallpaper.getList("tags", String.class));
        indexed.put("category", wallpaper.getString("category"));
        indexed.put("status", "PUBLISHED");
        indexed.put("authorId", wallpaper.get("author", Document.class).getString("id"));
        Document dimensions = wallpaper.get("dimensions", Document.class);
        if (dimensions != null) {
            Map<String, Object> size = new LinkedHashMap<>();
            size.put("width", dimensions.getInteger("width"));
            size.put("height", dimensions.getInteger("height"));
            indexed.put("dimensions", size);
        }
        indexed.put("favoriteCount", Math.max(0, ((Number) wallpaper.get("favoriteCount")).intValue()));
        indexed.put("createdAt", instant(wallpaper.getDate("createdAt")));
        indexed.put("updatedAt", instant(wallpaper.getDate("updatedAt")));
        return indexed;
    }

    private static String instant(Date date) {
        return date.toInstant().toString();
    }

    /** Whether the document is one that the index holds. */
    static boolean indexed(Document wallpaper) {
        return "PUBLISHED".equals(wallpaper.getString("status"));
    }
}
