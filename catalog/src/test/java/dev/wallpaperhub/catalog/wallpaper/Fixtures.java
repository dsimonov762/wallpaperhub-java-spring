package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.problem.AppException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import org.bson.Document;
import tools.jackson.databind.json.JsonMapper;

/** Documents as the collection of the contract stores them (the tests that write them to a real MongoDB prove that it accepts them). */
final class Fixtures {

    static final String ALICE = "00000000-0000-4000-8000-000000000001";
    static final String BOB = "00000000-0000-4000-8000-000000000002";

    /** The moment at which a wallpaper is created in the tests. */
    static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");

    private Fixtures() {}

    /** A valid asset id: {@code ast_} and 26 characters of the ULID alphabet. */
    static String asset(int n) {
        return "ast_" + String.format("%026d", n);
    }

    /** The creation with the key of the caller, against an idempotency store in memory. */
    static IdempotentWallpapers idempotent(WallpaperService service) {
        return new IdempotentWallpapers(
                service, new FakeIdempotency(), JsonMapper.builder().build());
    }

    static Clock clock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    /** A service whose media knows one READY wallpaper asset of Alice, {@code asset(50)}. */
    static WallpaperService service(WallpaperStore store) {
        FakeMediaClient media = new FakeMediaClient();
        media.add(FakeMediaClient.ready(asset(50), ALICE, "WALLPAPER"));
        FakeWallpaperEvents events = new FakeWallpaperEvents();
        return new WallpaperService(store, media, new FakeAuthorLookup(), events, new FakeWallpaperIndexer(), clock());
    }

    /** The status of the problem that a failure becomes. */
    static int status(Throwable failure) {
        return ((AppException) failure).status();
    }

    /** The message key of the problem that a failure becomes. */
    static String code(Throwable failure) {
        return ((AppException) failure).code();
    }

    /** A valid wallpaper id: {@code wp_} and 26 characters of the ULID alphabet. */
    static String id(int n) {
        return "wp_" + String.format("%026d", n);
    }

    static Document published(int n, String createdAt, String category, List<String> tags, String authorId, int width) {
        Document document = base(n, "PUBLISHED", createdAt, category, tags, authorId);
        document.put(
                "variants",
                List.of(
                        new Document("kind", "THUMBNAIL")
                                .append("url", "http://localhost:9000/m/" + n + "/thumbnail.webp")
                                .append("width", 320)
                                .append("height", 180),
                        new Document("kind", "FULL")
                                .append("url", "http://localhost:9000/m/" + n + "/full.webp")
                                .append("width", width)
                                .append("height", width * 9 / 16)));
        document.put("dimensions", new Document("width", width).append("height", width * 9 / 16));
        document.put("palette", List.of("#2b3a2f", "#8aa08c"));
        document.put("blurhash", "LKO2?U%2Tw=w]~RBVZRi};RPxuwH");
        return document;
    }

    static Document pending(int n, String authorId) {
        Document document = base(n, "PENDING_MEDIA", "2026-11-09T12:00:00Z", "NATURE", List.of(), authorId);
        document.put("variants", List.of());
        document.put("dimensions", null);
        document.put("palette", List.of());
        return document;
    }

    private static Document base(
            int n, String status, String createdAt, String category, List<String> tags, String authorId) {
        Date created = Date.from(Instant.parse(createdAt));
        return new Document("_id", id(n))
                .append("title", "Wallpaper " + n)
                .append("description", "About " + n)
                .append("tags", tags)
                .append("category", category)
                .append("status", status)
                .append("assetId", asset(n))
                .append(
                        "author",
                        new Document("id", authorId)
                                .append("username", ALICE.equals(authorId) ? "alice" : "bob")
                                .append("displayName", "Author")
                                .append("avatarUrl", null))
                .append("favoriteCount", 0)
                .append("viewCount", 0)
                .append("downloadCount", 0)
                .append("createdAt", created)
                .append("updatedAt", created)
                .append("version", 1);
    }
}
