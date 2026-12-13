package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.idempotency.IdempotencyKey;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import dev.wallpaperhub.platform.web.Pagination;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The operations of contracts/openapi/catalog.yaml that exist so far: {@code GET /wallpapers}, {@code GET /wallpapers/{id}} and
 * {@code POST /wallpapers}.
 */
@RestController
@RequestMapping("/api/v1/wallpapers")
class WallpaperController {

    private static final List<String> CATEGORIES =
            List.of("NATURE", "ABSTRACT", "ANIMALS", "ARCHITECTURE", "SPACE", "TECHNOLOGY", "MINIMAL", "OTHER");
    private static final String TAG_PATTERN = "[a-z0-9-]{1,30}";
    private static final String UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final List<String> MODERATOR_ROLES = List.of("ROLE_MODERATOR", "ROLE_ADMIN");

    private final WallpaperService service;
    private final IdempotentWallpapers creations;

    WallpaperController(WallpaperService service, IdempotentWallpapers creations) {
        this.service = service;
        this.creations = creations;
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
        if (!issues.isEmpty()) {
            throw new ValidationFailedException(issues);
        }
        WallpaperSort order = WallpaperSort.parse(sort);
        WallpaperFilter filter = new WallpaperFilter(category, tags, authorId, minWidth, minHeight);
        return service.list(callerId(authentication), filter, order, page, size);
    }

    @GetMapping("/{id}")
    ResponseEntity<WallpaperResponse> get(Authentication authentication, @PathVariable String id) {
        boolean moderator = authentication.getAuthorities().stream()
                .anyMatch(authority -> MODERATOR_ROLES.contains(authority.getAuthority()));
        WallpaperView view = service.get(id, callerId(authentication), moderator);
        return ResponseEntity.ok().eTag(Long.toString(view.version())).body(view.wallpaper());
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
    private static String callerId(Authentication authentication) {
        try {
            return UUID.fromString(authentication.getName()).toString();
        } catch (IllegalArgumentException e) {
            throw AppException.forbidden(null);
        }
    }
}
