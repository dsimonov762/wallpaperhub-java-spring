package dev.wallpaperhub.notification.inbox;

import dev.wallpaperhub.platform.problem.AppException;
import java.util.LinkedHashMap;
import java.util.Map;

/** The values of the {@code sort} parameter of {@code GET /notifications}; anything else is {@code pagination.sort-not-allowed}. */
enum NotificationSort {
    NEWEST("createdAt,desc"),
    OLDEST("createdAt,asc");

    private static final String ALLOWED = "createdAt,desc, createdAt,asc";

    private final String parameter;

    NotificationSort(String parameter) {
        this.parameter = parameter;
    }

    boolean ascending() {
        return this == OLDEST;
    }

    static NotificationSort parse(String sort) {
        if (sort == null || sort.isBlank()) {
            return NEWEST;
        }
        String wanted = sort.strip();
        for (NotificationSort value : values()) {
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
