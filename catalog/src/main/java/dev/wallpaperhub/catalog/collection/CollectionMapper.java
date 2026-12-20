package dev.wallpaperhub.catalog.collection;

import java.util.Date;
import org.bson.Document;

/** A stored document to the {@code Collection} of catalog.yaml. */
final class CollectionMapper {

    private CollectionMapper() {}

    static CollectionView view(Document document) {
        return new CollectionView(response(document), ((Number) document.get("version")).longValue());
    }

    static CollectionResponse response(Document document) {
        return new CollectionResponse(
                document.getString("_id"),
                document.getString("ownerId"),
                document.getString("title"),
                document.getString("description"),
                document.getList("wallpaperIds", String.class),
                document.get("createdAt", Date.class).toInstant(),
                document.get("updatedAt", Date.class).toInstant());
    }
}
