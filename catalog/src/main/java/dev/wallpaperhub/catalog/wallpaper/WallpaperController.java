package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.idempotency.IdempotencyKey;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import dev.wallpaperhub.platform.web.ETags;
import dev.wallpaperhub.platform.web.Pagination;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The operations of contracts/openapi/catalog.yaml on a wallpaper that exist so far: {@code GET /wallpapers}, {@code GET
 * /wallpapers/{id}}, {@code POST /wallpapers}, {@code PUT}, {@code PATCH} and {@code DELETE /wallpapers/{id}}, and {@code POST} and
 * {@code DELETE /wallpapers/{id}/favorite}, and {@code POST /wallpapers/{id}/moderation}.
 */
@RestController
@RequestMapping("/api/v1/wallpapers")
class WallpaperController {

    static final List<String> CATEGORIES =
            List.of("NATURE", "ABSTRACT", "ANIMALS", "ARCHITECTURE", "SPACE", "TECHNOLOGY", "MINIMAL", "OTHER");
    static final String TAG_PATTERN = "[a-z0-9-]{1,30}";
    private static final String UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final List<String> MODERATOR_ROLES = List.of("ROLE_MODERATOR", "ROLE_ADMIN");

    private final WallpaperService service;
    private final IdempotentWallpapers creations;
    private final ViewCounter views;

    WallpaperController(WallpaperService service, IdempotentWallpapers creations, ViewCounter views) {
        this.service = service;
        this.creations = creations;
        this.views = views;
    }

    /**
     * A view is a read of a {@code PUBLISHED} wallpaper by somebody who is not its author: the author looking at his own work, a moderator
     * looking at one that is waiting, and the reads of the other operations (a favorite, an edit) are not views.
     */
    static void countView(ViewCounter views, WallpaperResponse wallpaper, String callerId) {
        if ("PUBLISHED".equals(wallpaper.status())
                && !callerId.equals(wallpaper.author().id())) {
            views.record(wallpaper.id(), callerId);
        }
    }

    @GetMapping
    WallpaperPageResponse list(
            Authentication authentication,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) String category,
            @RequestParam(name = "tag", required = false) List<String> tags,
            @RequestParam(required = false) String authorId,
            @RequestParam(required = false) Integer minWidth,
            @RequestParam(required = false) Integer minHeight) {
        Pagination.requireValidSize(size);
        List<Issue> issues = new ArrayList<>();
        if (page < 0) {
            issues.add(new Issue("page", "Min", Map.of("min", 0)));
        }
        if (size < 1) {
            issues.add(new Issue("size", "Min", Map.of("min", 1)));
        }
        issues.addAll(filterIssues(category, tags, authorId, minWidth, minHeight));
        if (!issues.isEmpty()) {
            throw new ValidationFailedException(issues);
        }
        WallpaperSort order = WallpaperSort.parse(sort);
        WallpaperFilter filter = new WallpaperFilter(category, tags, authorId, minWidth, minHeight);
        return service.list(callerId(authentication), filter, order, page, size);
    }

    /** What is wrong with the conditions of a listing (the REST parameters and the GraphQL {@code WallpaperFilter} follow the same rules). */
    static List<Issue> filterIssues(
            String category, List<String> tags, String authorId, Integer minWidth, Integer minHeight) {
        List<Issue> issues = new ArrayList<>();
        if (category != null && !CATEGORIES.contains(category)) {
            issues.add(new Issue("category", "OneOf", Map.of("allowed", String.join(", ", CATEGORIES))));
        }
        if (tags != null) {
            if (tags.size() > WallpaperService.MAX_TAGS) {
                issues.add(new Issue("tag", "MaxItems", Map.of("max", WallpaperService.MAX_TAGS)));
            }
            if (tags.stream().anyMatch(tag -> !tag.matches(TAG_PATTERN))) {
                issues.add(new Issue("tag", "Pattern"));
            }
        }
        if (authorId != null && !authorId.matches(UUID_PATTERN)) {
            issues.add(new Issue("authorId", "Pattern"));
        }
        if (minWidth != null && minWidth < 1) {
            issues.add(new Issue("minWidth", "Min", Map.of("min", 1)));
        }
        if (minHeight != null && minHeight < 1) {
            issues.add(new Issue("minHeight", "Min", Map.of("min", 1)));
        }
        return issues;
    }

    @GetMapping("/{id}")
    ResponseEntity<WallpaperResponse> get(Authentication authentication, @PathVariable String id) {
        String caller = callerId(authentication);
        WallpaperView view = service.get(id, caller, isModerator(authentication));
        countView(views, view.wallpaper(), caller);
        return ok(view);
    }

    @PutMapping("/{id}")
    ResponseEntity<WallpaperResponse> replace(
            Authentication authentication,
            @PathVariable String id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody ReplaceWallpaperRequest request) {
        Long expected = ETags.expectedVersion(ifMatch);
        return ok(service.replace(id, callerId(authentication), isModerator(authentication), request, expected));
    }

    @PatchMapping("/{id}")
    ResponseEntity<WallpaperResponse> patch(
            Authentication authentication,
            @PathVariable String id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody PatchWallpaperRequest request) {
        if (request.isEmptyUpdate()) {
            throw new AppException(400, "validation-failed", null, Map.of());
        }
        Long expected = ETags.expectedVersion(ifMatch);
        return ok(service.patch(id, callerId(authentication), isModerator(authentication), request, expected));
    }

    @PostMapping("/{id}/moderation")
    ResponseEntity<WallpaperResponse> moderate(
            Authentication authentication, @PathVariable String id, @Valid @RequestBody ModerationRequest request) {
        return ok(service.moderate(id, callerId(authentication), isModerator(authentication), request));
    }

    @PostMapping("/{id}/favorite")
    FavoriteState favorite(Authentication authentication, @PathVariable String id) {
        return service.favorite(id, callerId(authentication), isModerator(authentication));
    }

    @DeleteMapping("/{id}/favorite")
    FavoriteState unfavorite(Authentication authentication, @PathVariable String id) {
        return service.unfavorite(id, callerId(authentication), isModerator(authentication));
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(Authentication authentication, @PathVariable String id) {
        service.delete(id, callerId(authentication), isModerator(authentication));
        return ResponseEntity.noContent().build();
    }

    private static ResponseEntity<WallpaperResponse> ok(WallpaperView view) {
        return ResponseEntity.ok().eTag(Long.toString(view.version())).body(view.wallpaper());
    }

    static boolean isModerator(Authentication authentication) {
        return authentication.getAuthorities().stream()
                .anyMatch(authority -> MODERATOR_ROLES.contains(authority.getAuthority()));
    }

    @PostMapping
    ResponseEntity<WallpaperResponse> create(
            Authentication authentication,
            @Valid @RequestBody CreateWallpaperRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        if (idempotencyKey != null && !IdempotencyKey.isValid(idempotencyKey)) {
            throw new ValidationFailedException(List.of(new Issue("Idempotency-Key", "Pattern")));
        }
        return creations.create(callerId(authentication), request, idempotencyKey);
    }

    /** The {@code sub} of the token is the user id; a subject that is not a UUID owns and favorites nothing. */
    static String callerId(Authentication authentication) {
        try {
            return UUID.fromString(authentication.getName()).toString();
        } catch (IllegalArgumentException e) {
            throw AppException.forbidden(null);
        }
    }
}
