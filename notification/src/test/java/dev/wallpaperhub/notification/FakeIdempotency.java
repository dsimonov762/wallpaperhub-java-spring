package dev.wallpaperhub.notification;

import dev.wallpaperhub.platform.idempotency.Claim;
import dev.wallpaperhub.platform.idempotency.IdempotencyStore;
import dev.wallpaperhub.platform.idempotency.StoredResponse;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** An {@link IdempotencyStore} in memory, with the semantics of the Redis one (the RedisIdempotencyStoreTest of platform holds that one to them). */
public class FakeIdempotency implements IdempotencyStore {

    private record Entry(String requestHash, StoredResponse response) {}

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    @Override
    public synchronized Claim claim(String principal, String key, String requestHash) {
        Entry entry = entries.get(principal + ":" + key);
        if (entry == null) {
            entries.put(principal + ":" + key, new Entry(requestHash, null));
            return Claim.proceed();
        }
        if (!entry.requestHash().equals(requestHash)) {
            return Claim.reused();
        }
        return entry.response() == null ? Claim.inProgress() : Claim.replay(entry.response());
    }

    @Override
    public synchronized void complete(String principal, String key, StoredResponse response) {
        entries.computeIfPresent(principal + ":" + key, (k, entry) -> new Entry(entry.requestHash(), response));
    }

    @Override
    public synchronized void release(String principal, String key) {
        entries.remove(principal + ":" + key);
    }

    public boolean holds(String principal, String key) {
        return entries.containsKey(principal + ":" + key);
    }
}
