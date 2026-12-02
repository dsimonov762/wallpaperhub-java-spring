package dev.wallpaperhub.media.asset;

import dev.wallpaperhub.media.asset.MediaRepository.AssetKeys;
import dev.wallpaperhub.media.storage.Bucket;
import dev.wallpaperhub.media.storage.ObjectStorage;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Everything media holds for one user, removed: the cleanup when {@code account.user.deleted.v1} arrives. The same order as the deletion of one asset by its owner
 * ({@link MediaService#delete}): the objects first, then the row (its variants go with it), so a storage that fails halfway leaves rows that the next try finds
 * again, never objects that nothing points to. Safe to run again at any point; an asset that the pipeline is working on is removed too (its job then finds no
 * row, and what it already put into the storage is picked up by the cleanup of orphan objects).
 */
@Component
public class OwnerAssets {

    private static final int BATCH = 100;
    private static final Logger LOG = LoggerFactory.getLogger(OwnerAssets.class);

    private final MediaRepository repository;
    private final ObjectStorage storage;

    OwnerAssets(MediaRepository repository, ObjectStorage storage) {
        this.repository = repository;
        this.storage = storage;
    }

    /** Removes every asset of the owner; returns how many there were. */
    public int removeAllOf(UUID owner) {
        int removed = 0;
        List<AssetKeys> batch = repository.keysOf(owner, BATCH);
        while (!batch.isEmpty()) {
            List<String> ids = batch.stream().map(AssetKeys::id).toList();
            for (VariantRow variant : repository.variants(ids)) {
                storage.delete(Bucket.PUBLIC, variant.key());
            }
            for (AssetKeys asset : batch) {
                storage.delete(Bucket.ORIGINALS, asset.originalKey());
                repository.delete(asset.id(), null);
                removed++;
            }
            batch = repository.keysOf(owner, BATCH);
        }
        if (removed > 0) {
            LOG.info("the {} assets of a deleted user were removed", removed);
        }
        return removed;
    }
}
