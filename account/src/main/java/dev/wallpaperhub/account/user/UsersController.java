package dev.wallpaperhub.account.user;

import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The user operations of contracts/openapi/account.yaml, except registration ({@code RegistrationController}) and the
 * educational token endpoints ({@code AuthController}). Avatar and banner need media-service as well ({@link ProfileImages}).
 */
@RestController
@RequestMapping("/api/v1/users")
class UsersController {

    private static final String ROLE_ADMIN = "ROLE_ADMIN";

    private final UserService service;
    private final ProfileImages images;
    private final DeletionService deletion;

    UsersController(UserService service, ProfileImages images, DeletionService deletion) {
        this.service = service;
        this.images = images;
        this.deletion = deletion;
    }

    @GetMapping("/me")
    ResponseEntity<UserResponse> me(Authentication authentication) {
        UserView view = service.view(callerId(authentication));
        return ResponseEntity.ok().eTag(Long.toString(view.version())).body(view.user());
    }

    @PatchMapping("/me")
    ResponseEntity<UserResponse> updateMe(
            Authentication authentication,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody UpdateProfileRequest request) {
        if (request.isEmptyUpdate()) {
            throw new AppException(400, "validation-failed", null, Map.of());
        }
        Long expected = ETags.expectedVersion(ifMatch);
        return ok(service.updateProfile(callerId(authentication), request, expected));
    }

    @PutMapping("/me/avatar")
    ResponseEntity<UserResponse> setAvatar(
            Authentication authentication,
            @RequestHeader(name = "Authorization") String authorization,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody SetImageRequest request) {
        return setImage(authentication, ImageKind.AVATAR, authorization, ifMatch, request);
    }

    @PutMapping("/me/banner")
    ResponseEntity<UserResponse> setBanner(
            Authentication authentication,
            @RequestHeader(name = "Authorization") String authorization,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody SetImageRequest request) {
        return setImage(authentication, ImageKind.BANNER, authorization, ifMatch, request);
    }

    private ResponseEntity<UserResponse> setImage(
            Authentication authentication,
            ImageKind kind,
            String authorization,
            String ifMatch,
            SetImageRequest request) {
        Long expected = ETags.expectedVersion(ifMatch);
        return ok(images.set(callerId(authentication), kind, request.getAssetId(), expected, authorization));
    }

    @GetMapping("/{id}")
    PublicUserResponse get(@PathVariable UUID id) {
        return PublicUserResponse.of(service.view(id).user());
    }

    @GetMapping
    UserPageResponse list(
            Authentication authentication,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) UserStatus status) {
        Pagination.requireValidSize(size);
        if (!isAdmin(authentication)) {
            throw AppException.forbidden(null);
        }
        List<ValidationFailedException.Issue> issues = new ArrayList<>();
        if (page < 0) {
            issues.add(new ValidationFailedException.Issue("page", "Min", Map.of("min", 0)));
        }
        if (size < 1) {
            issues.add(new ValidationFailedException.Issue("size", "Min", Map.of("min", 1)));
        }
        if (q != null && q.length() > 100) {
            issues.add(new ValidationFailedException.Issue("q", "MaxLength", Map.of("max", 100)));
        }
        if (!issues.isEmpty()) {
            throw new ValidationFailedException(issues);
        }
        return UserPageResponse.of(service.list(q, status, page, size, UserSort.parse(sort)));
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(Authentication authentication, @PathVariable UUID id) {
        deletion.delete(id, callerId(authentication), isAdmin(authentication));
        return ResponseEntity.noContent().build();
    }

    private static ResponseEntity<UserResponse> ok(UserEntity user) {
        return ResponseEntity.ok().eTag(Long.toString(user.getVersion())).body(UserResponse.of(user));
    }

    /** The {@code sub} of the token is the user id (a user id is a UUID, SERVICE-SPEC section 4). */
    private static UUID callerId(Authentication authentication) {
        try {
            return UUID.fromString(authentication.getName());
        } catch (IllegalArgumentException e) {
            throw AppException.notFound("user.not-found");
        }
    }

    private static boolean isAdmin(Authentication authentication) {
        return authentication.getAuthorities().stream().anyMatch(a -> ROLE_ADMIN.equals(a.getAuthority()));
    }
}
