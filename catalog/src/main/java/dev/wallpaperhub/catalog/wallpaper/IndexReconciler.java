package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.search.WallpaperIndex;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Compares MongoDB and the search index and has the indexer fix what differs. The indexer's own writes can be lost (a restart with
 * changes waiting, more than it keeps, two instances that cross), a favorite is never written by it, and a document can be changed or
 * removed by hand; this is the repair for all of them. Two scans in batches, neither keeps more than one batch in memory:
 * <ol>
 *   <li>every {@code PUBLISHED} wallpaper of MongoDB against the index: missing, or a document that is not the one that
 *       {@link IndexedWallpapers} makes of the wallpaper (an older title, tags, {@code favoriteCount}, ...) is reported to the indexer;
 *   <li>every document of the index against MongoDB: one whose wallpaper is gone or is not {@code PUBLISHED} is reported to the indexer.
 * </ol>
 * Nothing is written here: the indexer reads the current state of a reported wallpaper when it writes it, so a wallpaper that changed
 * during the scan is written as it is then and never as the scan saw it.
 */
class IndexReconciler {

    static final int BATCH = 500;

    private static final Logger LOG = LoggerFactory.getLogger(IndexReconciler.class);

    /** What one run found: how many wallpapers of MongoDB it looked at, and how many it reported for a write and for a removal. */
    record Report(long scanned, long rewritten, long removed) {}

    private final WallpaperStore store;
    private final WallpaperIndex index;
    private final WallpaperIndexer indexer;

    IndexReconciler(WallpaperStore store, WallpaperIndex index, WallpaperIndexer indexer) {
        this.store = store;
        this.index = index;
        this.indexer = indexer;
    }

    /** One run. Whatever fails (MongoDB, Elasticsearch) ends it with an exception; the job logs it and runs again later. */
    Report run() {
        long[] counts = new long[3];
        scanWallpapers(counts);
        scanIndex(counts);
        Report report = new Report(counts[0], counts[1], counts[2]);
        LOG.info(
                "the search index was compared with MongoDB: {} wallpapers looked at, {} to write, {} to remove",
                report.scanned(),
                report.rewritten(),
                report.removed());
        return report;
    }

    private void scanWallpapers(long[] counts) {
        String after = "";
        while (true) {
            List<Document> batch = store.publishedAfter(after, BATCH);
            if (batch.isEmpty()) {
                return;
            }
            List<String> ids = new ArrayList<>();
            for (Document wallpaper : batch) {
                ids.add(wallpaper.getString("_id"));
            }
            Map<String, Map<String, Object>> indexed = index.fetch(ids);
            for (Document wallpaper : batch) {
                String id = wallpaper.getString("_id");
                counts[0]++;
                if (!IndexedWallpapers.document(wallpaper).equals(indexed.get(id))) {
                    indexer.changed(id);
                    counts[1]++;
                }
            }
            after = ids.get(ids.size() - 1);
            if (batch.size() < BATCH) {
                return;
            }
        }
    }

    private void scanIndex(long[] counts) {
        index.forEachId(BATCH, ids -> {
            Map<String, Document> found = store.findAll(ids);
            for (String id : ids) {
                Document wallpaper = found.get(id);
                if (wallpaper == null || !IndexedWallpapers.indexed(wallpaper)) {
                    indexer.changed(id);
                    counts[2]++;
                }
            }
        });
    }
}
