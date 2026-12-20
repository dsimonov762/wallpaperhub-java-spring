package dev.wallpaperhub.catalog.collection;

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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** {@code /collections} of catalog.yaml (optional): every operation is for the owner, any authenticated user. */
@RestController
@RequestMapping("/api/v1/collections")
class CollectionController {

    private final CollectionService service;
    private final IdempotentCollections creations;

    CollectionController(CollectionService service, IdempotentCollections creations) {
        this.service = service;
        this.creations = creations;
    }

    @GetMapping
    CollectionPageResponse list(
            Authentication authentication,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String sort) {
        Pagination.requireValidSize(size);
        List<Issue> issues = new ArrayList<>();
        if (page < 0) {
            issues.add(new Issue("page", "Min", Map.of("min", 0)));
        }
        if (size < 1) {
            issues.add(new Issue("size", "Min", Map.of("min", 1)));
        }
        if (!issues.isEmpty()) {
            throw new ValidationFailedException(issues);
        }
        return service.list(callerId(authentication), CollectionSort.parse(sort), page, size);
    }

    @PostMapping
    ResponseEntity<CollectionResponse> create(
            Authentication authentication,
            @Valid @RequestBody CollectionRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        if (idempotencyKey != null && !IdempotencyKey.isValid(idempotencyKey)) {
            throw new ValidationFailedException(List.of(new Issue("Idempotency-Key", "Pattern")));
        }
        return creations.create(callerId(authentication), request, idempotencyKey);
    }

    @GetMapping("/{id}")
    ResponseEntity<CollectionResponse> get(Authentication authentication, @PathVariable String id) {
        return ok(service.get(id, callerId(authentication)));
    }

    @PutMapping("/{id}")
    ResponseEntity<CollectionResponse> replace(
            Authentication authentication,
            @PathVariable String id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody CollectionRequest request) {
        Long expected = ETags.expectedVersion(ifMatch);
        return ok(service.replace(id, callerId(authentication), request, expected));
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(Authentication authentication, @PathVariable String id) {
        service.delete(id, callerId(authentication));
        return ResponseEntity.noContent().build();
    }

    private static ResponseEntity<CollectionResponse> ok(CollectionView view) {
        return ResponseEntity.ok().eTag(Long.toString(view.version())).body(view.collection());
    }

    /** The {@code sub} of the token is the user id; a subject that is not a UUID owns nothing. */
    static String callerId(Authentication authentication) {
        try {
            return UUID.fromString(authentication.getName()).toString();
        } catch (IllegalArgumentException e) {
            throw AppException.forbidden(null);
        }
    }
}
