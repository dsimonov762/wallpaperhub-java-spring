package dev.wallpaperhub.catalog.wallpaper;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;
import com.mongodb.client.result.UpdateResult;
import dev.wallpaperhub.catalog.account.Author;
import dev.wallpaperhub.catalog.media.MediaAsset;
import dev.wallpaperhub.platform.problem.AppException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.stereotype.Component;

/**
 * The {@code wallpapers} and {@code favorites} collections. Documents are read as plain {@link Document}s and mapped by hand: with
 * the collection's strict {@code $jsonSchema} (no additional properties) a mapper that adds a {@code _class} field would make every
 * write fail.
 */
@Component
class MongoWallpaperStore implements WallpaperStore {

    private static final String PUBLISHED = "PUBLISHED";

    private final MongoCollection<Document> wallpapers;
    private final MongoCollection<Document> favorites;

    MongoWallpaperStore(MongoDatabase database) {
        this.wallpapers = database.getCollection("wallpapers");
        this.favorites = database.getCollection("favorites");
    }

    @Override
    public Optional<Document> find(String id) {
        return Optional.ofNullable(wallpapers.find(Filters.eq("_id", id)).first());
    }

    @Override
    public void insert(Document wallpaper) {
        try {
            wallpapers.insertOne(wallpaper);
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() == ErrorCategory.DUPLICATE_KEY) {
                throw AppException.conflict("wallpaper.asset-already-used");
            }
            throw e;
        }
    }

    @Override
    public Optional<Document> publishPending(String assetId, MediaAsset asset, Date now) {
        Document media = WallpaperDocuments.mediaFields(asset);
        List<Bson> changes = new ArrayList<>();
        changes.add(Updates.set("status", "PUBLISHED"));
        media.forEach((field, value) -> changes.add(Updates.set(field, value)));
        return pending(assetId, now, changes);
    }

    @Override
    public Optional<Document> rejectPending(String assetId, Date now) {
        return pending(assetId, now, List.of(Updates.set("status", "REJECTED")));
    }

    @Override
    public Optional<Document> update(
            String id, Long expectedVersion, Document set, Collection<String> unset, Date now) {
        Bson filter = expectedVersion == null
                ? Filters.eq("_id", id)
                : Filters.and(Filters.eq("_id", id), Filters.eq("version", expectedVersion));
        List<Bson> changes = new ArrayList<>();
        set.forEach((field, value) -> changes.add(Updates.set(field, value)));
        unset.forEach(field -> changes.add(Updates.unset(field)));
        changes.add(Updates.set("updatedAt", now));
        changes.add(Updates.inc("version", 1));
        FindOneAndUpdateOptions after = new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER);
        return Optional.ofNullable(wallpapers.findOneAndUpdate(filter, Updates.combine(changes), after));
    }

    @Override
    public boolean delete(String id) {
        boolean deleted = wallpapers.deleteOne(Filters.eq("_id", id)).getDeletedCount() > 0;
        if (deleted) {
            favorites.deleteMany(Filters.eq("wallpaperId", id));
        }
        return deleted;
    }

    @Override
    public long refreshAuthor(Author author) {
        Bson changes = Updates.combine(
                Updates.set("author.username", author.username()),
                Updates.set("author.displayName", author.displayName()),
                Updates.set("author.avatarUrl", author.avatarUrl()));
        Bson filter = Filters.eq("author.id", author.id());
        UpdateResult result = wallpapers.updateMany(filter, changes);
        return result.getModifiedCount();
    }

    @Override
    public long removeAllOf(String authorId, Date now) {
        Bson filter = Filters.and(Filters.eq("author.id", authorId), Filters.ne("status", "REMOVED"));
        Bson changes = Updates.combine(
                Updates.set("status", "REMOVED"), Updates.set("updatedAt", now), Updates.inc("version", 1));
        UpdateResult result = wallpapers.updateMany(filter, changes);
        return result.getModifiedCount();
    }

    /** One atomic step: only a wallpaper that is still PENDING_MEDIA changes, however many events or requests meet here. */
    private Optional<Document> pending(String assetId, Date now, List<Bson> changes) {
        List<Bson> all = new ArrayList<>(changes);
        all.add(Updates.set("updatedAt", now));
        all.add(Updates.inc("version", 1));
        Bson filter = Filters.and(Filters.eq("assetId", assetId), Filters.eq("status", "PENDING_MEDIA"));
        FindOneAndUpdateOptions options = new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER);
        return Optional.ofNullable(wallpapers.findOneAndUpdate(filter, Updates.combine(all), options));
    }

    @Override
    public Slice list(WallpaperFilter filter, WallpaperSort sort, int page, int size) {
        Bson query = query(filter);
        long total = wallpapers.countDocuments(query);
        long offset = (long) page * size;
        if (offset >= total) {
            return new Slice(List.of(), total);
        }
        List<Document> items = new ArrayList<>();
        wallpapers.find(query).sort(order(sort)).skip((int) offset).limit(size).into(items);
        return new Slice(items, total);
    }

    @Override
    public Set<String> favoritedBy(String userId, Collection<String> wallpaperIds) {
        Set<String> ids = new HashSet<>();
        if (wallpaperIds.isEmpty()) {
            return ids;
        }
        Bson query = Filters.and(Filters.eq("userId", userId), Filters.in("wallpaperId", wallpaperIds));
        for (Document favorite : favorites.find(query).projection(Projections.include("wallpaperId"))) {
            ids.add(favorite.getString("wallpaperId"));
        }
        return ids;
    }

    private static Bson query(WallpaperFilter filter) {
        List<Bson> conditions = new ArrayList<>();
        conditions.add(Filters.eq("status", PUBLISHED));
        if (filter.category() != null) {
            conditions.add(Filters.eq("category", filter.category()));
        }
        if (filter.tags() != null && !filter.tags().isEmpty()) {
            conditions.add(Filters.all("tags", filter.tags()));
        }
        if (filter.authorId() != null) {
            conditions.add(Filters.eq("author.id", filter.authorId()));
        }
        if (filter.minWidth() != null) {
            conditions.add(Filters.gte("dimensions.width", filter.minWidth()));
        }
        if (filter.minHeight() != null) {
            conditions.add(Filters.gte("dimensions.height", filter.minHeight()));
        }
        return Filters.and(conditions);
    }

    /** The id is the last key of every order, so that pages never overlap when two wallpapers share the first key. */
    private static Bson order(WallpaperSort sort) {
        Bson newest = Sorts.orderBy(Sorts.descending("createdAt"), Sorts.descending("_id"));
        Bson oldest = Sorts.orderBy(Sorts.ascending("createdAt"), Sorts.ascending("_id"));
        Bson favorites = Sorts.orderBy(Sorts.descending("favoriteCount"), newest);
        return switch (sort) {
            case NEWEST -> newest;
            case OLDEST -> oldest;
            case MOST_FAVORITED -> favorites;
        };
    }
}
