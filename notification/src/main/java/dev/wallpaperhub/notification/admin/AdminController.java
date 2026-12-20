package dev.wallpaperhub.notification.admin;

import dev.wallpaperhub.notification.inbox.NotificationResponse;
import dev.wallpaperhub.notification.security.Caller;
import dev.wallpaperhub.platform.idempotency.IdempotencyKey;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** {@code POST /admin/notifications/test} of notification.yaml: administrators only. */
@RestController
@RequestMapping("/api/v1/admin/notifications")
class AdminController {

    private final IdempotentTestNotifications tests;

    AdminController(IdempotentTestNotifications tests) {
        this.tests = tests;
    }

    @PostMapping("/test")
    ResponseEntity<NotificationResponse> test(
            Authentication authentication,
            @Valid @RequestBody(required = false) TestNotificationRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        if (!Caller.isAdmin(authentication)) {
            throw AppException.forbidden(null);
        }
        if (idempotencyKey != null && !IdempotencyKey.isValid(idempotencyKey)) {
            throw new ValidationFailedException(List.of(new Issue("Idempotency-Key", "Pattern")));
        }
        TestNotificationRequest body = request == null ? new TestNotificationRequest(null, null) : request;
        return tests.send(Caller.id(authentication), body, idempotencyKey);
    }
}
