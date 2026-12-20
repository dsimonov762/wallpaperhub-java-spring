package dev.wallpaperhub.catalog.collection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bson.Document;

/** {@link CollectionStore} in memory, for the tests of the service and the controller; MongoCollectionStoreTest holds the real one to it. */
final class FakeCollectionStore implements CollectionStore {

    final Map<String, Document> collections = new LinkedHashMap<>();

    /** When set, {@link #insert} throws it (once). */
    RuntimeException insertFailure;

    void add(Document document) {
        collections.put(document.getString("_id"), document);
    }

    @Override
    public void insert(Document collection) {
        if (insertFailure != null) {
            RuntimeException failure = insertFailure;
            insertFailure = null;
            throw failure;
        }
        add(collection);
    }

    @Override
    public Optional<Document> find(String id) {
        return Optional.ofNullable(collections.get(id));
    }

    @Override
    public Slice list(String ownerId, CollectionSort sort, int page, int size) {
        List<Document> owned = new ArrayList<>();
        for (Document document : collections.values()) {
            if (ownerId.equals(document.getString("ownerId"))) {
                owned.add(document);
            }
        }
        owned.sort(order(sort));
        long offset = (long) page * size;
        if (offset >= owned.size()) {
            return new Slice(List.of(), owned.size());
        }
        int to = (int) Math.min(owned.size(), offset + size);
        return new Slice(owned.subList((int) offset, to), owned.size());
    }

    @Override
    public Optional<Document> replace(
            String id, String ownerId, Long expectedVersion, Document set, Collection<String> unset, Date now) {
        Document document = collections.get(id);
        if (document == null || !ownerId.equals(document.getString("ownerId"))) {
            return Optional.empty();
        }
        long version = ((Number) document.get("version")).longValue();
        if (expectedVersion != null && expectedVersion != version) {
            return Optional.empty();
        }
        document.putAll(set);
        unset.forEach(document::remove);
        document.put("updatedAt", now);
        document.put("version", version + 1);
        return Optional.of(document);
    }

    @Override
    public boolean delete(String id, String ownerId) {
        Document document = collections.get(id);
        if (document == null || !ownerId.equals(document.getString("ownerId"))) {
            return false;
        }
        collections.remove(id);
        return true;
    }

    @Override
    public long deleteAllOf(String ownerId) {
        long before = collections.size();
        collections.values().removeIf(d -> ownerId.equals(d.getString("ownerId")));
        return before - collections.size();
    }

    private static Comparator<Document> order(CollectionSort sort) {
        Comparator<Document> byCreated = Comparator.comparing(d -> d.get("createdAt", Date.class));
        Comparator<Document> byTitle = Comparator.comparing(d -> d.getString("title"));
        Comparator<Document> byId = Comparator.comparing(d -> d.getString("_id"));
        return switch (sort) {
            case NEWEST -> byCreated.thenComparing(byId).reversed();
            case OLDEST -> byCreated.thenComparing(byId);
            case TITLE -> byTitle.thenComparing(byId);
        };
    }
}
