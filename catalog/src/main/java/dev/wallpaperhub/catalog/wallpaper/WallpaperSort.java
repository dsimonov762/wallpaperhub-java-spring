package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.problem.AppException;
import java.util.LinkedHashMap;
import java.util.Map;

/** The values of the {@code sort} parameter of {@code GET /wallpapers}; anything else is {@code pagination.sort-not-allowed}. */
enum WallpaperSort {
    NEWEST("createdAt,desc"),
    OLDEST("createdAt,asc"),
    MOST_FAVORITED("favoriteCount,desc");

    private static final String ALLOWED = "createdAt,desc, createdAt,asc, favoriteCount,desc";

    private final String parameter;

    WallpaperSort(String parameter) {
        this.parameter = parameter;
    }

    static WallpaperSort parse(String sort) {
        if (sort == null || sort.isBlank()) {
            return NEWEST;
        }
        String wanted = sort.strip();
        for (WallpaperSort value : values()) {
            if (value.parameter.equals(wanted)) {
                return value;
            }
        }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("field", wanted.split(",", 2)[0]);
        args.put("allowed", ALLOWED);
        throw new AppException(400, "validation-failed", "pagination.sort-not-allowed", args);
    }
}
