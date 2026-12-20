package dev.wallpaperhub.notification.inbox;

import dev.wallpaperhub.notification.security.Caller;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import dev.wallpaperhub.platform.web.Pagination;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET /notifications} and {@code POST /notifications/{id}/read} of notification.yaml: the inbox of the caller. */
@RestController
@RequestMapping("/api/v1/notifications")
class NotificationController {

    private final InboxService service;

    NotificationController(InboxService service) {
        this.service = service;
    }

    @GetMapping
    NotificationPageResponse list(
            Authentication authentication,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Boolean unread) {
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
        return service.list(Caller.id(authentication), unread, NotificationSort.parse(sort), page, size);
    }

    @PostMapping("/{id}/read")
    ResponseEntity<Void> markRead(Authentication authentication, @PathVariable String id) {
        service.markRead(Caller.id(authentication), id);
        return ResponseEntity.noContent().build();
    }
}
