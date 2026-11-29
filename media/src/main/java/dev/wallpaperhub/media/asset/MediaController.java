package dev.wallpaperhub.media.asset;

import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import dev.wallpaperhub.platform.web.Pagination;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * The operations of contracts/openapi/media.yaml that only read: {@code GET /media/{id}} and {@code GET /media}. The upload checks
 * its parts and then answers 501 (it is the validated-multipart endpoint of the conformance suite); storing the file, the pipeline,
 * {@code DELETE} and the presigned URL are later increments of WP-S2.
 */
@RestController
@RequestMapping("/api/v1/media")
class MediaController {

    private static final String ROLE_INTERNAL = "ROLE_internal";
    private static final List<String> PURPOSES = List.of("AVATAR", "BANNER", "WALLPAPER");
    private static final List<String> STATUSES = List.of("PROCESSING", "READY", "REJECTED");

    private final MediaService service;

    MediaController(MediaService service) {
        this.service = service;
    }

    @GetMapping("/{id}")
    ResponseEntity<MediaAssetResponse> get(Authentication authentication, @PathVariable String id) {
        AssetView view = service.get(id, authentication.getName(), hasRole(authentication, ROLE_INTERNAL));
        return ResponseEntity.ok().eTag(Long.toString(view.version())).body(view.asset());
    }

    @GetMapping
    MediaPageResponse list(
            Authentication authentication,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) String purpose,
            @RequestParam(required = false) String status) {
        Pagination.requireValidSize(size);
        List<Issue> issues = new ArrayList<>();
        if (page < 0) {
            issues.add(new Issue("page", "Min", Map.of("min", 0)));
        }
        if (size < 1) {
            issues.add(new Issue("size", "Min", Map.of("min", 1)));
        }
        oneOf("purpose", purpose, PURPOSES, issues);
        oneOf("status", status, STATUSES, issues);
        if (!issues.isEmpty()) {
            throw new ValidationFailedException(issues);
        }
        boolean newestFirst = MediaService.newestFirst(sort);
        return service.list(callerId(authentication), purpose, status, newestFirst, page, size);
    }

    /** Validates the two parts (README 10); the rest of the upload follows in WP-S2. */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<Void> upload(
            @RequestPart(name = "file", required = false) MultipartFile file,
            @RequestParam(name = "purpose", required = false) String purpose) {
        List<Issue> issues = new ArrayList<>();
        if (file == null || file.isEmpty()) {
            issues.add(new Issue("file", "NotNull"));
        }
        if (purpose == null) {
            issues.add(new Issue("purpose", "NotNull"));
        } else {
            oneOf("purpose", purpose, PURPOSES, issues);
        }
        if (!issues.isEmpty()) {
            throw new ValidationFailedException(issues);
        }
        throw AppException.notImplemented();
    }

    private static void oneOf(String field, String value, List<String> allowed, List<Issue> issues) {
        if (value != null && !allowed.contains(value)) {
            issues.add(new Issue(field, "OneOf", Map.of("allowed", String.join(", ", allowed))));
        }
    }

    /** The {@code sub} of the token is the user id; a subject that is not a UUID owns nothing. */
    private static UUID callerId(Authentication authentication) {
        try {
            return UUID.fromString(authentication.getName());
        } catch (IllegalArgumentException e) {
            throw AppException.forbidden(null);
        }
    }

    private static boolean hasRole(Authentication authentication, String role) {
        return authentication.getAuthorities().stream().anyMatch(a -> role.equals(a.getAuthority()));
    }
}
