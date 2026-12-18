package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.search.WallpaperIndex;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Writes the changes of wallpapers to Elasticsearch, off the request: {@link #changed} only notes the id and asks the worker to
 * {@link #flush}. A flush reads the <em>current</em> documents from MongoDB (so any number of changes of one wallpaper is one write,
 * and an older state is never written after a newer one by the same instance) and applies them to the index in one bulk request:
 * a {@code PUBLISHED} wallpaper is indexed, one in any other status, or gone, is taken out. A change that could not be written stays
 * noted and is tried again by the next flush; the worker flushes every {@code retryDelay} for that. Up to {@code MAX_WAITING} ids are
 * kept: more would mean that Elasticsearch has been away for very long, and the reconcile of C5c repairs what was dropped.
 */
class ElasticsearchIndexer implements WallpaperIndexer, AutoCloseable {

    static final int MAX_WAITING = 10_000;
    static final int BATCH = 500;

    private static final Logger LOG = LoggerFactory.getLogger(ElasticsearchIndexer.class);

    private final WallpaperStore store;
    private final WallpaperIndex index;
    private final Executor worker;
    private final Runnable stop;
    private final Set<String> waiting = ConcurrentHashMap.newKeySet();
    private final Set<String> waitingAuthors = ConcurrentHashMap.newKeySet();

    /** Flushes on {@code worker}: a direct executor makes every call synchronous (tests). */
    ElasticsearchIndexer(WallpaperStore store, WallpaperIndex index, Executor worker) {
        this(store, index, worker, () -> {});
    }

    private ElasticsearchIndexer(WallpaperStore store, WallpaperIndex index, Executor worker, Runnable stop) {
        this.store = store;
        this.index = index;
        this.worker = worker;
        this.stop = stop;
    }

    /** An indexer with one daemon thread of its own that also flushes every {@code retryDelay}; {@link #close} stops it. */
    static ElasticsearchIndexer running(WallpaperStore store, WallpaperIndex index, Duration retryDelay) {
        ScheduledExecutorService thread = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("catalog-indexer").daemon().factory());
        ElasticsearchIndexer indexer = new ElasticsearchIndexer(store, index, thread, thread::shutdown);
        long millis = retryDelay.toMillis();
        var _ = thread.scheduleWithFixedDelay(indexer::flush, millis, millis, TimeUnit.MILLISECONDS);
        return indexer;
    }

    @Override
    public void changed(String wallpaperId) {
        if (waiting.size() < MAX_WAITING) {
            waiting.add(wallpaperId);
        } else {
            LOG.error("{} changes wait for Elasticsearch, {} is not noted", MAX_WAITING, wallpaperId);
        }
        wake();
    }

    @Override
    public void authorRemoved(String authorId) {
        waitingAuthors.add(authorId);
        wake();
    }

    private void wake() {
        try {
            worker.execute(this::flush);
        } catch (RejectedExecutionException e) {
            LOG.warn("the indexer is stopped: the changes that wait are not written");
        }
    }

    /** Writes what waits: first the removed authors, then up to {@link #BATCH} wallpapers (more of them are asked for again). Never throws. */
    void flush() {
        try {
            flushAuthors();
            List<String> ids = take();
            if (ids.isEmpty()) {
                return;
            }
            if (write(ids) && !waiting.isEmpty()) {
                wake();
            }
        } catch (RuntimeException e) {
            LOG.error("the indexer failed", e);
        }
    }

    private void flushAuthors() {
        for (String authorId : List.copyOf(waitingAuthors)) {
            try {
                long deleted = index.deleteByAuthor(authorId);
                waitingAuthors.remove(authorId);
                LOG.info("the wallpapers of the user {} are out of the index ({} documents)", authorId, deleted);
            } catch (RuntimeException e) {
                LOG.warn("the wallpapers of the user {} are still in the index: {}", authorId, e.getMessage());
            }
        }
    }

    private List<String> take() {
        List<String> ids = new ArrayList<>();
        Iterator<String> each = waiting.iterator();
        while (each.hasNext() && ids.size() < BATCH) {
            String id = each.next();
            each.remove();
            ids.add(id);
        }
        return ids;
    }

    /** @return whether the write went through, so that more can follow at once; the ids that did not are noted again */
    private boolean write(List<String> ids) {
        try {
            Map<String, Document> current = store.findAll(ids);
            List<WallpaperIndex.Change> changes = new ArrayList<>();
            for (String id : ids) {
                Document wallpaper = current.get(id);
                if (wallpaper != null && IndexedWallpapers.indexed(wallpaper)) {
                    changes.add(WallpaperIndex.Change.upsert(id, IndexedWallpapers.document(wallpaper)));
                } else {
                    changes.add(WallpaperIndex.Change.delete(id));
                }
            }
            Set<String> again = index.apply(changes);
            waiting.addAll(again);
            if (!again.isEmpty()) {
                LOG.warn("{} wallpapers could not be written to the index yet and will be tried again", again.size());
            }
            return again.isEmpty();
        } catch (RuntimeException e) {
            waiting.addAll(ids);
            LOG.warn("{} wallpapers are not in the index yet, will be tried again: {}", ids.size(), e.getMessage());
            return false;
        }
    }

    @Override
    public void close() {
        stop.run();
    }
}
