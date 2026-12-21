package dev.wallpaperhub.notification.inbox;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import tools.jackson.databind.json.JsonMapper;

/**
 * The inbox in Redis, with the keys of contracts/db-schema/redis/keys.yaml: {@code notif:{id}} (a hash), {@code inbox:{user}} and {@code
 * inbox:unread:{user}} (sorted sets of ids by creation time in milliseconds) and the channel {@code inbox:live:{user}}. The writes are Lua
 * scripts ({@code resources/redis/*.lua}), so that a crash cannot leave half an entry (the atomic recipes of the contract).
 */
public class RedisInboxStore implements InboxStore {

    private static final DefaultRedisScript<Long> CREATE = script("create-notification.lua");
    private static final DefaultRedisScript<Long> MARK_READ = script("mark-read.lua");

    private final StringRedisTemplate redis;
    private final JsonMapper mapper;
    private final int keep;
    private final Duration ttl;

    /**
     * @param keep how many of the newest entries an inbox keeps (500 in the contract)
     * @param ttl how long an entry lives (90 days in the contract)
     */
    public RedisInboxStore(StringRedisTemplate redis, JsonMapper mapper, int keep, Duration ttl) {
        this.redis = redis;
        this.mapper = mapper;
        this.keep = keep;
        this.ttl = ttl;
    }

    private static DefaultRedisScript<Long> script(String name) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("redis/" + name));
        script.setResultType(Long.class);
        return script;
    }

    static String entryKey(String id) {
        return "notif:" + id;
    }

    static String inboxKey(String userId) {
        return "inbox:" + userId;
    }

    static String unreadKey(String userId) {
        return "inbox:unread:" + userId;
    }

    static String liveChannel(String userId) {
        return "inbox:live:" + userId;
    }

    @Override
    public void create(Notification n, String liveFrame) {
        String score = Long.toString(n.createdAt().toEpochMilli());
        List<String> args = new ArrayList<>(
                List.of(n.id(), score, Long.toString(ttl.toSeconds()), Integer.toString(keep), liveFrame));
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("id", n.id());
        fields.put("userId", n.userId());
        fields.put("type", n.type().name());
        fields.put("title", n.title());
        fields.put("body", n.body());
        fields.put("data", mapper.writeValueAsString(n.data()));
        fields.put("read", n.read() ? "1" : "0");
        fields.put("readAt", n.readAt() == null ? "" : Long.toString(n.readAt().toEpochMilli()));
        fields.put("createdAt", score);
        fields.forEach((name, value) -> {
            args.add(name);
            args.add(value);
        });
        List<String> keys =
                List.of(entryKey(n.id()), inboxKey(n.userId()), unreadKey(n.userId()), liveChannel(n.userId()));
        redis.execute(CREATE, keys, args.toArray());
    }

    @Override
    public Slice page(String userId, Boolean unread, boolean ascending, int page, int size) {
        long offset = (long) page * size;
        List<String> ids;
        long total;
        if (Boolean.FALSE.equals(unread)) {
            // the read ones: the inbox without the unread index (an inbox holds at most the newest 500, so this is
            // small)
            List<String> all = ids(inboxKey(userId), ascending, 0, -1);
            Set<String> unreadIds = Set.copyOf(ids(unreadKey(userId), true, 0, -1));
            List<String> read =
                    all.stream().filter(id -> !unreadIds.contains(id)).toList();
            total = read.size();
            int from = (int) Math.min(offset, read.size());
            ids = read.subList(from, (int) Math.min(offset + size, read.size()));
        } else {
            String key = Boolean.TRUE.equals(unread) ? unreadKey(userId) : inboxKey(userId);
            Long count = redis.opsForZSet().zCard(key);
            total = count == null ? 0 : count;
            ids = ids(key, ascending, offset, offset + size - 1);
        }
        List<Notification> items = new ArrayList<>();
        for (String id : ids) {
            Notification found = load(userId, id);
            if (found != null) {
                items.add(found);
            }
        }
        return new Slice(items, total);
    }

    @Override
    public boolean markRead(String userId, String id, Instant now) {
        Long done = redis.execute(
                MARK_READ, List.of(entryKey(id), unreadKey(userId)), userId, Long.toString(now.toEpochMilli()), id);
        return done != null && done == 1;
    }

    @Override
    public List<Notification> since(String userId, String afterId, int limit) {
        String key = inboxKey(userId);
        Double afterScore = redis.opsForZSet().score(key, afterId);
        List<String> ids = new ArrayList<>();
        if (afterScore == null) {
            ids.addAll(ids(key, false, 0, (long) limit - 1L));
            Collections.reverse(ids);
        } else {
            var tuples = redis.opsForZSet().rangeByScoreWithScores(key, afterScore, Double.POSITIVE_INFINITY, 0, limit);
            for (var tuple : tuples == null ? List.<ZSetOperations.TypedTuple<String>>of() : tuples) {
                String id = tuple.getValue();
                Double score = tuple.getScore();
                // entries made in the same millisecond are ordered by id, as in the index
                if (id != null && score != null && (score > afterScore || id.compareTo(afterId) > 0)) {
                    ids.add(id);
                }
            }
        }
        List<Notification> items = new ArrayList<>();
        for (String id : ids) {
            Notification found = load(userId, id);
            if (found != null) {
                items.add(found);
            }
        }
        return items;
    }

    @Override
    public long deleteAll(String userId) {
        List<String> ids = ids(inboxKey(userId), true, 0, -1);
        List<String> keys = new ArrayList<>();
        for (String id : ids) {
            keys.add(entryKey(id));
        }
        keys.add(inboxKey(userId));
        keys.add(unreadKey(userId));
        redis.delete(keys);
        return ids.size();
    }

    private List<String> ids(String key, boolean ascending, long from, long to) {
        Set<String> ids = ascending
                ? redis.opsForZSet().range(key, from, to)
                : redis.opsForZSet().reverseRange(key, from, to);
        return ids == null ? List.of() : List.copyOf(ids);
    }

    /** The entry, or {@code null} for an id whose hash has expired: the id is taken out of the indexes, as the contract says readers do. */
    private Notification load(String userId, String id) {
        Map<Object, Object> hash = redis.opsForHash().entries(entryKey(id));
        if (hash.isEmpty()) {
            redis.opsForZSet().remove(inboxKey(userId), id);
            redis.opsForZSet().remove(unreadKey(userId), id);
            return null;
        }
        String readAt = field(hash, "readAt");
        return new Notification(
                id,
                field(hash, "userId"),
                NotificationType.valueOf(field(hash, "type")),
                field(hash, "title"),
                field(hash, "body"),
                data(field(hash, "data")),
                "1".equals(field(hash, "read")),
                readAt.isEmpty() ? null : Instant.ofEpochMilli(Long.parseLong(readAt)),
                Instant.ofEpochMilli(Long.parseLong(field(hash, "createdAt"))));
    }

    private static String field(Map<Object, Object> hash, String name) {
        Object value = hash.get(name);
        return value == null ? "" : value.toString();
    }

    private Map<String, String> data(String json) {
        Map<String, String> data = new LinkedHashMap<>();
        if (json.isEmpty()) {
            return data;
        }
        Map<?, ?> raw = mapper.readValue(json, Map.class);
        raw.forEach((name, value) -> data.put(String.valueOf(name), String.valueOf(value)));
        return data;
    }
}
