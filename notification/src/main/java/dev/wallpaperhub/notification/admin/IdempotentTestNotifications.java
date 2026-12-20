package dev.wallpaperhub.notification.admin;

import dev.wallpaperhub.notification.account.UserDirectory;
import dev.wallpaperhub.notification.inbox.InboxService;
import dev.wallpaperhub.notification.inbox.NotificationResponse;
import dev.wallpaperhub.notification.inbox.NotificationType;
import dev.wallpaperhub.platform.idempotency.IdempotencyKey;
import dev.wallpaperhub.platform.idempotency.IdempotencyStore;
import dev.wallpaperhub.platform.idempotency.IdempotentOperation;
import dev.wallpaperhub.platform.idempotency.StoredResponse;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /admin/notifications/test} with the {@code Idempotency-Key} of the contract (README 5.2): the same request again (same
 * caller, same body) gets the first {@code 201} back and makes no second notification; the same key for another request is {@code 409
 * idempotency.key-reused}, and while the first request still runs {@code 409 idempotency.in-progress}. Without a key every request
 * makes a notification.
 */
@Component
class IdempotentTestNotifications {

    private final InboxService inbox;
    private final UserDirectory users;
    private final IdempotentOperation idempotent;
    private final JsonMapper mapper;

    IdempotentTestNotifications(InboxService inbox, UserDirectory users, IdempotencyStore store, JsonMapper mapper) {
        this.inbox = inbox;
        this.users = users;
        this.idempotent = new IdempotentOperation(store);
        this.mapper = mapper;
    }

    ResponseEntity<NotificationResponse> send(String callerId, TestNotificationRequest request, String key) {
        String recipient = request.userId() == null ? callerId : request.userId();
        String message = request.message() == null ? TestNotificationRequest.DEFAULT_MESSAGE : request.message();
        return idempotent.run(
                callerId,
                key,
                () -> requestHash(recipient, message),
                () -> created(callerId, recipient, message),
                this::remember,
                this::replay);
    }

    private ResponseEntity<NotificationResponse> created(String callerId, String recipient, String message) {
        if (!recipient.equals(callerId)) {
            // 404 user.not-found for a user that account does not know (the token of the caller vouches for him)
            users.find(recipient);
        }
        NotificationResponse entry = inbox.add(
                recipient, NotificationType.TEST, TestNotificationRequest.DEFAULT_MESSAGE, message, Map.of());
        return ResponseEntity.status(HttpStatus.CREATED).body(entry);
    }

    private StoredResponse remember(ResponseEntity<NotificationResponse> answer) {
        return new StoredResponse(201, Map.of(), mapper.writeValueAsString(answer.getBody()));
    }

    private ResponseEntity<NotificationResponse> replay(StoredResponse response) {
        NotificationResponse body = mapper.readValue(response.body(), NotificationResponse.class);
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }

    /** The identity of the request: who it is for and what it says. */
    static String requestHash(String recipient, String message) {
        String identity = String.join("\n", "POST /api/v1/admin/notifications/test", recipient, message);
        return IdempotencyKey.requestHash(identity);
    }
}
