package dev.wallpaperhub.catalog.collection;

import dev.wallpaperhub.platform.problem.AppException;
import java.util.LinkedHashMap;
import java.util.Map;

/** The values of the {@code sort} parameter of {@code GET /collections}; anything else is {@code pagination.sort-not-allowed}. */
enum CollectionSort {
    NEWEST("createdAt,desc"),
    OLDEST("createdAt,asc"),
    TITLE("title,asc");

    private static final String ALLOWED = "createdAt,desc, createdAt,asc, title,asc";

    private final String parameter;

    CollectionSort(String parameter) {
        this.parameter = parameter;
    }

    static CollectionSort parse(String sort) {
        if (sort == null || sort.isBlank()) {
            return NEWEST;
        }
        String wanted = sort.strip();
        for (CollectionSort value : values()) {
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
