package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import dev.wallpaperhub.platform.web.Pagination;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET /users/me/favorites} of contracts/openapi/catalog.yaml: keyset (cursor) paging, the only list that has it. */
@RestController
@RequestMapping("/api/v1/users/me/favorites")
class FavoritesController {

    private static final int MAX_CURSOR_LENGTH = 512;

    private final WallpaperService service;

    FavoritesController(WallpaperService service) {
        this.service = service;
    }

    @GetMapping
    FavoritesPage list(
            Authentication authentication,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String cursor) {
        Pagination.requireValidSize(size);
        List<Issue> issues = new ArrayList<>();
        if (size < 1) {
            issues.add(new Issue("size", "Min", Map.of("min", 1)));
        }
        if (cursor != null && (cursor.isEmpty() || cursor.length() > MAX_CURSOR_LENGTH)) {
            issues.add(new Issue("cursor", "Size", Map.of("min", 1, "max", MAX_CURSOR_LENGTH)));
        }
        if (!issues.isEmpty()) {
            throw new ValidationFailedException(issues);
        }
        return service.myFavorites(WallpaperController.callerId(authentication), size, cursor);
    }
}
