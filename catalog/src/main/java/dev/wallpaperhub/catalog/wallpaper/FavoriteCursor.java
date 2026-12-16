package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.problem.AppException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The position in the favorites of a user: the row after which the next page starts, as the pair the rows are ordered by
 * (time of the favorite, then the id of the row; both newest first). The text of the cursor is opaque to the client: base64url of a
 * version, the user, the time and the row. It names the user, so that the cursor of one user is not valid for another
 * ({@code pagination.invalid-cursor}).
 */
record FavoriteCursor(long createdAt, String rowId) {

    private static final String VERSION = "f1";
    private static final Pattern ROW_ID = Pattern.compile("[0-9a-f]{24}");

    static FavoriteCursor of(WallpaperStore.Favorite favorite) {
        return new FavoriteCursor(favorite.createdAt().toInstant().toEpochMilli(), favorite.id());
    }

    String encode(String userId) {
        String plain = String.join(":", VERSION, userId, Long.toString(createdAt), rowId);
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        return encoder.encodeToString(plain.getBytes(StandardCharsets.UTF_8));
    }

    /** @throws AppException {@code 400 pagination.invalid-cursor} for anything that this service did not write for this user */
    static FavoriteCursor decode(String text, String userId) {
        try {
            String plain = new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8);
            String[] parts = plain.split(":", -1);
            boolean valid = parts.length == 4
                    && VERSION.equals(parts[0])
                    && userId.equals(parts[1])
                    && ROW_ID.matcher(parts[3]).matches();
            if (valid) {
                return new FavoriteCursor(Long.parseLong(parts[2]), parts[3]);
            }
        } catch (IllegalArgumentException e) {
            // not base64 or not a number: the same answer as for any other text
        }
        throw invalid();
    }

    private static AppException invalid() {
        return new AppException(400, "validation-failed", "pagination.invalid-cursor", Map.of());
    }
}
