package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import dev.wallpaperhub.platform.web.Pagination;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Relay paging of contracts/graphql/catalog.graphqls on top of the page and size of the services. The listings and the search have
 * no keyset, so their cursor is the position (the number of items before the next one) and nothing else; it carries a hash of what
 * was asked ({@code scope}), so that a cursor from another query, or one that was not made here, is refused
 * ({@code pagination.invalid-cursor}). The favorites have a keyset of their own ({@link FavoriteCursor}).
 */
public final class GraphQlPaging {

    static final int DEFAULT_FIRST = 20;

    private static final String VERSION = "o1";
    private static final int MAX_CURSOR_LENGTH = 512;
    private static final long MAX_OFFSET = 1_000_000;

    private GraphQlPaging() {}

    /** The wallpapers of one page and the number of all of them. */
    record Chunk<T>(List<T> items, long total) {}

    /** Reads page {@code page} of {@code size} items. */
    interface Source<T> {

        Chunk<T> page(int page, int size);
    }

    /** One wallpaper of a connection and its cursor. */
    public record Edge(WallpaperResponse node, String cursor) {}

    /** {@code PageInfo}: forward only, so there is never a previous page. */
    public record PageInfo(boolean hasNextPage, boolean hasPreviousPage, String startCursor, String endCursor) {}

    /** {@code WallpaperConnection}. */
    public record Connection(List<Edge> edges, PageInfo pageInfo, int totalCount) {}

    /** {@code first}: 1 to 100, 20 when it is left out. */
    static int first(Integer first) {
        if (first == null) {
            return DEFAULT_FIRST;
        }
        Pagination.requireValidSize(first);
        if (first < 1) {
            throw new ValidationFailedException(List.of(new Issue("first", "Min", Map.of("min", 1))));
        }
        return first;
    }

    /** The position that a cursor of this scope stands for; 0 for no cursor. */
    static long offset(String after, String scope) {
        if (after == null) {
            return 0;
        }
        try {
            if (after.isEmpty() || after.length() > MAX_CURSOR_LENGTH) {
                throw invalidCursor();
            }
            String plain = new String(Base64.getUrlDecoder().decode(after), StandardCharsets.UTF_8);
            String[] parts = plain.split(":", -1);
            if (parts.length == 3 && VERSION.equals(parts[0]) && hash(scope).equals(parts[1])) {
                long offset = Long.parseLong(parts[2]);
                if (offset > 0 && offset <= MAX_OFFSET) {
                    return offset;
                }
            }
        } catch (IllegalArgumentException e) {
            // not base64 or not a number: the same answer as for any other text
        }
        throw invalidCursor();
    }

    static String cursor(String scope, long offset) {
        String plain = String.join(":", VERSION, hash(scope), Long.toString(offset));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * The {@code first} items from position {@code offset}. The source reads whole pages, so a position that is not a multiple of
     * {@code first} (the client changed {@code first} between two requests) takes the end of one page and the start of the next.
     */
    static <T> Chunk<T> window(long offset, int first, Source<T> source) {
        int page = (int) (offset / first);
        int skip = (int) (offset % first);
        Chunk<T> head = source.page(page, first);
        if (skip == 0) {
            return head;
        }
        List<T> items = new ArrayList<>(head.items()
                .subList(Math.min(skip, head.items().size()), head.items().size()));
        boolean more = (long) (page + 1) * first < head.total();
        if (more) {
            List<T> tail = source.page(page + 1, first).items();
            items.addAll(tail.subList(0, Math.min(skip, tail.size())));
        }
        return new Chunk<>(items, head.total());
    }

    /** The connection for the items that start at {@code offset} when {@code first} were asked for. */
    static Connection connection(String scope, long offset, int first, Chunk<WallpaperResponse> chunk) {
        List<Edge> edges = new ArrayList<>();
        for (int i = 0; i < chunk.items().size(); i++) {
            edges.add(new Edge(chunk.items().get(i), cursor(scope, offset + i + 1)));
        }
        boolean more = offset + first < chunk.total();
        String start = edges.isEmpty() ? null : edges.get(0).cursor();
        String end = edges.isEmpty() ? null : edges.get(edges.size() - 1).cursor();
        if (more) {
            // the page may be short (an item that is gone is left out): the next page still starts after the whole
            // window
            end = cursor(scope, offset + first);
        }
        return new Connection(edges, new PageInfo(more, false, start, end), count(chunk.total()));
    }

    /** The connection of a page of favorites: the cursors are the keyset's. */
    static Connection favorites(WallpaperService.FavoritesWindow window, long total) {
        List<Edge> edges = new ArrayList<>();
        for (WallpaperService.FavoriteEntry entry : window.entries()) {
            edges.add(new Edge(entry.wallpaper(), entry.cursor()));
        }
        String start = edges.isEmpty() ? null : edges.get(0).cursor();
        String end = edges.isEmpty() ? null : edges.get(edges.size() - 1).cursor();
        boolean more = window.nextCursor() != null;
        if (more) {
            end = window.nextCursor();
        }
        return new Connection(edges, new PageInfo(more, false, start, end), count(total));
    }

    private static int count(long total) {
        return (int) Math.min(total, Integer.MAX_VALUE);
    }

    private static String hash(String scope) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(scope.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java has SHA-256", e);
        }
    }

    private static AppException invalidCursor() {
        return new AppException(400, "validation-failed", "pagination.invalid-cursor", Map.of());
    }
}
