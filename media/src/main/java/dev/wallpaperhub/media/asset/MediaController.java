package dev.wallpaperhub.media.asset;

import dev.wallpaperhub.media.storage.PresignedUrl;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import dev.wallpaperhub.platform.web.Pagination;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * The operations of contracts/openapi/media.yaml: {@code GET /media/{id}}, {@code GET /media}, the upload (it stores the original and
 * answers 202; the pipeline is a later increment of WP-S2), {@code GET /media/{id}/url} and {@code DELETE /media/{id}}.
 */
@RestController
@RequestMapping("/api/v1/media")
class MediaController {

    /** {@code IdempotencyKey} of common.yaml. */
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    private static final String ROLE_INTERNAL = "ROLE_internal";
    private static final List<String> PURPOSES = List.of("AVATAR", "BANNER", "WALLPAPER");
    private static final List<String> STATUSES = List.of("PROCESSING", "READY", "REJECTED");

    private final MediaService service;
    private final UploadService uploads;

    MediaController(MediaService service, UploadService uploads) {
        this.service = service;
        this.uploads = uploads;
    }

    @GetMapping("/{id}")
    ResponseEntity<MediaAssetResponse> get(Authentication authentication, @PathVariable String id) {
        AssetView view = service.get(id, authentication.getName(), hasRole(authentication, ROLE_INTERNAL));
        return ResponseEntity.ok().eTag(Long.toString(view.version())).body(view.asset());
    }

    @GetMapping("/{id}/url")
    PresignedUrl url(
            Authentication authentication,
            @PathVariable String id,
            @RequestParam(defaultValue = "ORIGINAL") String variant,
            @RequestParam(defaultValue = "300") int expiresIn) {
        List<Issue> issues = new ArrayList<>();
        if (variant.isEmpty() || variant.length() > 32) {
            issues.add(new Issue("variant", "Size", Map.of("min", 1, "max", 32)));
        }
        if (expiresIn < 60) {
            issues.add(new Issue("expiresIn", "Min", Map.of("min", 60)));
        }
        if (expiresIn > 3600) {
            issues.add(new Issue("expiresIn", "Max", Map.of("max", 3600)));
        }
        if (!issues.isEmpty()) {
            throw new ValidationFailedException(issues);
        }
        return service.presign(id, authentication.getName(), variant, Duration.ofSeconds(expiresIn));
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(Authentication authentication, @PathVariable String id) {
        service.delete(id, authentication.getName());
        return ResponseEntity.noContent().build();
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

    /** Validates the two parts, then stores the original and answers 202: the pipeline (a later increment) takes it from there. */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<UploadAccepted> upload(
            Authentication authentication,
            @RequestPart(name = "file", required = false) MultipartFile file,
            @RequestParam(name = "purpose", required = false) String purpose,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        List<Issue> issues = new ArrayList<>();
        if (idempotencyKey != null && !IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
            issues.add(new Issue("Idempotency-Key", "Pattern"));
        }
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
        UploadAccepted accepted =
                uploads.upload(callerId(authentication), Purpose.valueOf(purpose), file, idempotencyKey);
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/media/" + accepted.assetId()))
                .body(accepted);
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
