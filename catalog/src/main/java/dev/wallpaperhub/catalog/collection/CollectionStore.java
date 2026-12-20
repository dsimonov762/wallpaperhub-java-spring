package dev.wallpaperhub.catalog.collection;

import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import org.bson.Document;

/** What the collections of a user need from the {@code collections} collection of contracts/db-schema/mongo/catalog.json. */
interface CollectionStore {

    /** One page of the collections of one owner and the number of all of them. */
    record Slice(List<Document> items, long total) {}

    void insert(Document collection);

    Optional<Document> find(String id);

    /** The collections of the owner in the given order, {@code page} counting from 0. */
    Slice list(String ownerId, CollectionSort sort, int page, int size);

    /**
     * Changes the collection of this owner: {@code set} and {@code unset} fields, {@code updatedAt}, and the version plus one; with an
     * {@code expectedVersion} only if the collection still has it. Empty if there is no such collection or it has another version
     * (the caller finds out which).
     */
    Optional<Document> replace(
            String id, String ownerId, Long expectedVersion, Document set, Collection<String> unset, Date now);

    /** Deletes the collection of this owner (never the wallpapers in it); false if there is none. */
    boolean delete(String id, String ownerId);

    /** Deletes every collection of the owner (the user is gone); returns how many. */
    long deleteAllOf(String ownerId);
}
