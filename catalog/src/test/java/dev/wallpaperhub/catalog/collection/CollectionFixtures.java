package dev.wallpaperhub.catalog.collection;

import dev.wallpaperhub.platform.problem.AppException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import org.bson.Document;

/** The users, ids and stored collections that the tests of collections share. */
final class CollectionFixtures {

    static final String ALICE = "00000000-0000-4000-8000-000000000001";
    static final String BOB = "00000000-0000-4000-8000-000000000002";

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    private CollectionFixtures() {}

    static Clock clock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    /** A valid wallpaper id: {@code wp_} and 26 characters of the ULID alphabet. */
    static String wallpaper(int n) {
        return "wp_" + String.format("%026d", n);
    }

    /** A valid collection id: {@code col_} and 26 characters of the ULID alphabet. */
    static String id(int n) {
        return "col_" + String.format("%026d", n);
    }

    /** A collection as the collection of the contract stores it, created {@code day} of December 2026. */
    static Document stored(int n, String ownerId, String title, int day, List<String> wallpaperIds) {
        Date created = Date.from(Instant.parse("2026-12-%02dT10:00:00Z".formatted(day)));
        return new Document("_id", id(n))
                .append("ownerId", ownerId)
                .append("title", title)
                .append("wallpaperIds", wallpaperIds)
                .append("createdAt", created)
                .append("updatedAt", created)
                .append("version", 0L);
    }

    static int status(Throwable failure) {
        return ((AppException) failure).status();
    }

    static String code(Throwable failure) {
        return ((AppException) failure).code();
    }
}
