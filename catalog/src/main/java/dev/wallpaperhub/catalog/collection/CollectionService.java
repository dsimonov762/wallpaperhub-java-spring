package dev.wallpaperhub.catalog.collection;

import dev.wallpaperhub.platform.id.Ulid;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.web.ETags;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Collections, the optional second entity (README 5.1): a private, ordered list of wallpaper ids with a title. Every operation is the
 * owner's: for anybody else a collection does not exist (the same {@code 404} as for an id that was never used, which the contract
 * gives no code of its own), so ids cannot be probed. It never asks the wallpapers anything.
 */
@Service
public class CollectionService {

    private static final Logger LOG = LoggerFactory.getLogger(CollectionService.class);

    private final CollectionStore store;
    private final Clock clock;

    CollectionService(CollectionStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    /** {@code POST /collections}: an empty or filled collection owned by the caller, at version 0. */
    CollectionView create(String ownerId, CollectionRequest request) {
        Instant now = clock.instant();
        Date date = Date.from(now);
        Document document = new Document("_id", "col_" + Ulid.next(now))
                .append("ownerId", ownerId)
                .append("title", request.title())
                .append("wallpaperIds", wallpaperIds(request))
                .append("createdAt", date)
                .append("updatedAt", date)
                .append("version", 0L);
        if (request.description() != null) {
            document.append("description", request.description());
        }
        store.insert(document);
        return CollectionMapper.view(document);
    }

    /** {@code GET /collections/{id}}. */
    CollectionView get(String id, String ownerId) {
        return CollectionMapper.view(owned(id, ownerId));
    }

    /** {@code GET /collections}: the caller's collections. */
    CollectionPageResponse list(String ownerId, CollectionSort sort, int page, int size) {
        CollectionStore.Slice slice = store.list(ownerId, sort, page, size);
        List<CollectionResponse> items =
                slice.items().stream().map(CollectionMapper::response).toList();
        int totalPages = (int) ((slice.total() + size - 1) / size);
        return new CollectionPageResponse(items, page, size, slice.total(), totalPages);
    }

    /**
     * {@code PUT /collections/{id}}: title, description and wallpaper ids become what the request says (a description that is left out
     * is cleared, ids that are left out are an empty list). With an {@code expectedVersion} only if the collection still has it.
     */
    CollectionView replace(String id, String ownerId, CollectionRequest request, Long expectedVersion) {
        Document set = new Document("title", request.title()).append("wallpaperIds", wallpaperIds(request));
        List<String> unset = request.description() == null ? List.of("description") : List.of();
        if (request.description() != null) {
            set.append("description", request.description());
        }
        Optional<Document> changed =
                store.replace(id, ownerId, expectedVersion, set, unset, Date.from(clock.instant()));
        if (changed.isEmpty()) {
            // not there, not his, or another version: owned() tells the 404 from the 409
            owned(id, ownerId);
            throw ETags.versionConflict();
        }
        return CollectionMapper.view(changed.get());
    }

    /** {@code DELETE /collections/{id}}: the collection only, never the wallpapers in it. */
    void delete(String id, String ownerId) {
        if (!store.delete(id, ownerId)) {
            throw AppException.notFound(null);
        }
    }

    /** The user is gone (account.user.deleted): so are his collections. Returns how many. Idempotent. */
    public long ownerDeleted(String ownerId) {
        long removed = store.deleteAllOf(ownerId);
        LOG.info("the user {} is gone: {} collections removed", ownerId, removed);
        return removed;
    }

    private Document owned(String id, String ownerId) {
        return store.find(id)
                .filter(document -> ownerId.equals(document.getString("ownerId")))
                .orElseThrow(() -> AppException.notFound(null));
    }

    /** The ids in the order they were given, each once (the contract says {@code uniqueItems}). */
    private static List<String> wallpaperIds(CollectionRequest request) {
        return request.wallpaperIds() == null ? List.of() : List.copyOf(new LinkedHashSet<>(request.wallpaperIds()));
    }
}
