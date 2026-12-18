package dev.wallpaperhub.catalog.search;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** The write side of the search index: what the indexer of catalog needs from Elasticsearch. */
public interface WallpaperIndex {

    /**
     * One change of one wallpaper.
     *
     * @param id the id of the wallpaper, which is the id of the document
     * @param document the document as {@code contracts/db-schema/elasticsearch/wallpapers-v1.json} maps it, or null to take the
     *     wallpaper out of the index
     */
    record Change(String id, Map<String, Object> document) {

        public static Change upsert(String id, Map<String, Object> document) {
            return new Change(id, document);
        }

        public static Change delete(String id) {
            return new Change(id, null);
        }
    }

    /**
     * Applies the changes in one request, in order.
     *
     * @return the ids whose change was refused for a reason that may pass (a busy or failing shard), to be tried again; a change that
     *     Elasticsearch refuses for good (a document that does not fit the mapping) is logged and not returned
     * @throws SearchUnavailableException when the request itself failed: none of the changes is known to have been applied
     */
    Set<String> apply(List<Change> changes);

    /**
     * What the index holds for the wallpapers.
     *
     * @return the document of every id that is in the index (the ones that are not are missing from the map)
     * @throws SearchUnavailableException when it failed
     */
    Map<String, Map<String, Object>> fetch(Collection<String> ids);

    /**
     * Hands the id of every document of the index to {@code sink}, in batches of at most {@code batch}, in no particular order.
     *
     * @throws SearchUnavailableException when it failed (some batches may have been handed over)
     */
    void forEachId(int batch, Consumer<List<String>> sink);

    /**
     * Takes every wallpaper of an author out of the index (one request, whatever their number).
     *
     * @return how many documents were deleted
     * @throws SearchUnavailableException when it failed
     */
    long deleteByAuthor(String authorId);
}
