package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.account.Author;
import dev.wallpaperhub.catalog.media.MediaAsset;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.bson.Document;

/** A new wallpaper as the collection of the contract stores it. */
final class WallpaperDocuments {

    private WallpaperDocuments() {}

    /** What a READY asset gives a wallpaper: variants, size, palette and blurhash, as the collection stores them. */
    static Document mediaFields(MediaAsset asset) {
        List<Document> variants = asset.variants().stream()
                .map(v -> new Document("kind", v.kind())
                        .append("url", v.url())
                        .append("width", v.width())
                        .append("height", v.height()))
                .toList();
        return new Document("variants", variants)
                .append("dimensions", new Document("width", asset.width()).append("height", asset.height()))
                .append("palette", asset.palette())
                .append("blurhash", asset.blurhash());
    }

    /**
     * An asset that media has finished (READY) is already processed, and no event will tell catalog so again: the wallpaper takes
     * its variants, size, palette and blurhash at once and is {@code PUBLISHED}. One that is still processing is
     * {@code PENDING_MEDIA}, with no variants, no dimensions and no palette, until the event of media fills them in.
     */
    static Document create(
            String id,
            CreateWallpaperRequest request,
            List<String> tags,
            MediaAsset asset,
            Author author,
            Instant now) {
        Date created = Date.from(now);
        Document document = new Document("_id", id).append("title", request.title());
        if (request.description() != null) {
            document.append("description", request.description());
        }
        document.append("tags", tags)
                .append("category", request.category())
                .append("status", asset.ready() ? "PUBLISHED" : "PENDING_MEDIA")
                .append("assetId", request.assetId());
        if (asset.ready()) {
            document.putAll(mediaFields(asset));
        } else {
            document.append("variants", List.of()).append("dimensions", null).append("palette", List.of());
        }
        Document who = new Document("id", author.id())
                .append("username", author.username())
                .append("displayName", author.displayName())
                .append("avatarUrl", author.avatarUrl());
        return document.append("author", who)
                .append("favoriteCount", 0)
                .append("viewCount", 0)
                .append("downloadCount", 0)
                .append("createdAt", created)
                .append("updatedAt", created)
                .append("version", 1);
    }
}
