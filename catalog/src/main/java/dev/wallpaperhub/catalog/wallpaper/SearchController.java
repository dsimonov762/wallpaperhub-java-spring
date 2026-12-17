package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.search.SearchQuery;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import dev.wallpaperhub.platform.web.Pagination;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /wallpapers/search} of contracts/openapi/catalog.yaml. A mapping of its own: {@code /wallpapers/search} is a literal, so
 * it wins over {@code /wallpapers/{id}} of the other controller. The rate limit of the contract is the gateway's.
 */
@RestController
@RequestMapping("/api/v1/wallpapers/search")
class SearchController {

    static final int MAX_QUERY_LENGTH = 100;

    private static final Set<String> FACETS = Set.of("CATEGORY", "TAG");

    private final WallpaperSearchService service;

    SearchController(WallpaperSearchService service) {
        this.service = service;
    }

    @GetMapping
    SearchPageResponse search(
            Authentication authentication,
            @RequestParam String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) List<String> facets,
            @RequestParam(required = false) String category,
            @RequestParam(name = "tag", required = false) List<String> tags,
            @RequestParam(defaultValue = "false") boolean autocomplete) {
        Pagination.requireValidSize(size);
        List<Issue> issues = new ArrayList<>();
        if (q.isBlank()) {
            issues.add(new Issue("q", "Size", Map.of("min", 1, "max", MAX_QUERY_LENGTH)));
        }
        if (page < 0) {
            issues.add(new Issue("page", "Min", Map.of("min", 0)));
        }
        if (size < 1) {
            issues.add(new Issue("size", "Min", Map.of("min", 1)));
        }
        if (facets != null && !FACETS.containsAll(facets)) {
            issues.add(new Issue("facets", "OneOf", Map.of("allowed", "CATEGORY, TAG")));
        }
        if (category != null && !WallpaperController.CATEGORIES.contains(category)) {
            String allowed = String.join(", ", WallpaperController.CATEGORIES);
            issues.add(new Issue("category", "OneOf", Map.of("allowed", allowed)));
        }
        if (tags != null) {
            if (tags.size() > WallpaperService.MAX_TAGS) {
                issues.add(new Issue("tag", "MaxItems", Map.of("max", WallpaperService.MAX_TAGS)));
            }
            if (tags.stream().anyMatch(tag -> !tag.matches(WallpaperController.TAG_PATTERN))) {
                issues.add(new Issue("tag", "Pattern"));
            }
        }
        if (!issues.isEmpty()) {
            throw new ValidationFailedException(issues);
        }
        if (q.length() > MAX_QUERY_LENGTH) {
            throw AppException.validation("search.query-too-long", "max", MAX_QUERY_LENGTH);
        }
        boolean noFacets = autocomplete || facets == null;
        List<String> wantedFacets = noFacets ? List.of() : List.copyOf(new LinkedHashSet<>(facets));
        List<String> allTags = tags == null ? List.of() : List.copyOf(new LinkedHashSet<>(tags));
        SearchQuery query = new SearchQuery(q.strip(), autocomplete, category, allTags, wantedFacets, page, size);
        return service.search(WallpaperController.callerId(authentication), query);
    }
}
