package dev.wallpaperhub.catalog.wallpaper;

import java.util.Date;
import java.util.List;
import org.bson.Document;

/** A stored document to the {@code Wallpaper} of catalog.yaml. */
final class WallpaperMapper {

    private WallpaperMapper() {}

    static WallpaperView view(Document document, boolean favoritedByMe) {
        return new WallpaperView(response(document, favoritedByMe), number(document, "version"));
    }

    static WallpaperResponse response(Document document, boolean favoritedByMe) {
        List<VariantResponse> variants = document.getList("variants", Document.class).stream()
                .map(v -> new VariantResponse(
                        v.getString("kind"), v.getString("url"), number(v, "width"), number(v, "height")))
                .toList();
        Document size = document.get("dimensions", Document.class);
        DimensionsResponse dimensions =
                size == null ? null : new DimensionsResponse(number(size, "width"), number(size, "height"));
        Document who = document.get("author", Document.class);
        String name = who.getString("displayName");
        String avatarUrl = who.getString("avatarUrl");
        AuthorResponse author = new AuthorResponse(who.getString("id"), who.getString("username"), name, avatarUrl);
        return new WallpaperResponse(
                document.getString("_id"),
                document.getString("title"),
                document.getString("description"),
                document.getList("tags", String.class),
                document.getString("category"),
                document.getString("status"),
                document.getString("assetId"),
                variants,
                dimensions,
                document.getList("palette", String.class),
                document.getString("blurhash"),
                author,
                number(document, "favoriteCount"),
                favoritedByMe,
                document.get("createdAt", Date.class).toInstant(),
                document.get("updatedAt", Date.class).toInstant());
    }

    /** A number is an int or a long in BSON, depending on who wrote it. */
    private static int number(Document document, String key) {
        return ((Number) document.get(key)).intValue();
    }
}
