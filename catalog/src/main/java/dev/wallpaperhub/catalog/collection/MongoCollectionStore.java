package dev.wallpaperhub.catalog.collection;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.stereotype.Component;

/**
 * {@link CollectionStore} on MongoDB. The collection, its validator and its indexes ({@code owner_created}, {@code owner_title}) come
 * from the contract (AGENTS.md rule 5), and every query here starts with the owner so that one of them serves it.
 */
@Component
class MongoCollectionStore implements CollectionStore {

    private final MongoCollection<Document> collections;

    MongoCollectionStore(MongoDatabase database) {
        this.collections = database.getCollection("collections");
    }

    @Override
    public void insert(Document collection) {
        collections.insertOne(collection);
    }

    @Override
    public Optional<Document> find(String id) {
        return Optional.ofNullable(collections.find(Filters.eq("_id", id)).first());
    }

    @Override
    public Slice list(String ownerId, CollectionSort sort, int page, int size) {
        Bson query = Filters.eq("ownerId", ownerId);
        long total = collections.countDocuments(query);
        long offset = (long) page * size;
        if (offset >= total) {
            return new Slice(List.of(), total);
        }
        List<Document> items = new ArrayList<>();
        collections.find(query).sort(order(sort)).skip((int) offset).limit(size).into(items);
        return new Slice(items, total);
    }

    private static Bson order(CollectionSort sort) {
        return switch (sort) {
            case NEWEST -> Sorts.orderBy(Sorts.descending("createdAt"), Sorts.descending("_id"));
            case OLDEST -> Sorts.orderBy(Sorts.ascending("createdAt"), Sorts.ascending("_id"));
            case TITLE -> Sorts.orderBy(Sorts.ascending("title"), Sorts.ascending("_id"));
        };
    }

    @Override
    public Optional<Document> replace(
            String id, String ownerId, Long expectedVersion, Document set, Collection<String> unset, Date now) {
        List<Bson> conditions = new ArrayList<>();
        conditions.add(Filters.eq("_id", id));
        conditions.add(Filters.eq("ownerId", ownerId));
        if (expectedVersion != null) {
            conditions.add(Filters.eq("version", expectedVersion));
        }
        List<Bson> changes = new ArrayList<>();
        set.forEach((field, value) -> changes.add(Updates.set(field, value)));
        unset.forEach(field -> changes.add(Updates.unset(field)));
        changes.add(Updates.set("updatedAt", now));
        changes.add(Updates.inc("version", 1));
        FindOneAndUpdateOptions after = new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER);
        return Optional.ofNullable(
                collections.findOneAndUpdate(Filters.and(conditions), Updates.combine(changes), after));
    }

    @Override
    public boolean delete(String id, String ownerId) {
        Bson filter = Filters.and(Filters.eq("_id", id), Filters.eq("ownerId", ownerId));
        return collections.deleteOne(filter).getDeletedCount() > 0;
    }

    @Override
    public long deleteAllOf(String ownerId) {
        return collections.deleteMany(Filters.eq("ownerId", ownerId)).getDeletedCount();
    }
}
