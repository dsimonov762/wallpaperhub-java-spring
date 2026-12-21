package dev.wallpaperhub.notification.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.notification.FakeIdempotency;
import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.account.FakeUserDirectory;
import dev.wallpaperhub.notification.inbox.InboxService;
import dev.wallpaperhub.notification.inbox.InboxStore;
import dev.wallpaperhub.notification.inbox.Notification;
import dev.wallpaperhub.notification.inbox.NotificationResponse;
import dev.wallpaperhub.notification.inbox.NotificationType;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import tools.jackson.databind.json.JsonMapper;

/** {@code POST /admin/notifications/test}: who may call it, who gets the notification, and what an {@code Idempotency-Key} does. */
class AdminControllerTest {

    private static final String KEY = "6b0a3f6e-91c4-4f3a-8d2b-0c1f5e7a9d44";

    /** The inbox in memory: only what these tests look at. */
    private static final class Inbox implements InboxStore {
        final List<Notification> entries = new ArrayList<>();

        @Override
        public void create(Notification notification, String liveFrame) {
            entries.add(notification);
        }

        @Override
        public Slice page(String userId, Boolean unread, boolean ascending, int page, int size) {
            return new Slice(List.of(), 0);
        }

        @Override
        public List<Notification> since(String userId, String afterId, int limit) {
            return List.of();
        }

        @Override
        public long deleteAll(String userId) {
            return 0;
        }

        @Override
        public boolean markRead(String userId, String id, Instant now) {
            return false;
        }
    }

    private Inbox inbox;
    private FakeUserDirectory users;
    private AdminController controller;
    private Authentication admin;
    private Authentication user;

    @BeforeEach
    void setUp() {
        inbox = new Inbox();
        users = new FakeUserDirectory().with(Fixtures.ALICE, "en").with(Fixtures.BOB, "en");
        JsonMapper mapper = JsonMapper.builder().build();
        InboxService service = new InboxService(inbox, mapper, Fixtures.clock());
        var tests = new IdempotentTestNotifications(service, users, new FakeIdempotency(), mapper);
        controller = new AdminController(tests);
        admin = new UsernamePasswordAuthenticationToken(
                Fixtures.ALICE, null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        user = new UsernamePasswordAuthenticationToken(
                Fixtures.BOB, null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
    }

    @Test
    void withoutABodyTheCallerGetsTheDefaultText() {
        ResponseEntity<NotificationResponse> answer = controller.test(admin, null, null);

        assertThat(answer.getStatusCode().value()).isEqualTo(201);
        assertThat(answer.getBody().type()).isEqualTo(NotificationType.TEST);
        assertThat(answer.getBody().body()).isEqualTo("Test notification");
        assertThat(inbox.entries).extracting(Notification::userId).containsExactly(Fixtures.ALICE);
    }

    @Test
    void theMessageAndTheRecipientCanBeGiven() {
        TestNotificationRequest request = new TestNotificationRequest(Fixtures.BOB, "Hello from the admin API");

        ResponseEntity<NotificationResponse> answer = controller.test(admin, request, null);

        assertThat(answer.getBody().body()).isEqualTo("Hello from the admin API");
        assertThat(inbox.entries).extracting(Notification::userId).containsExactly(Fixtures.BOB);
    }

    @Test
    void aUserWhoIsNotAnAdministratorIsForbidden() {
        Throwable failure = catchThrowable(() -> controller.test(user, null, null));

        assertThat(Fixtures.status(failure)).isEqualTo(403);
        assertThat(inbox.entries).isEmpty();
    }

    @Test
    void aRecipientThatAccountDoesNotKnowIsA404() {
        String stranger = "00000000-0000-4000-8000-0000000000ff";
        TestNotificationRequest request = new TestNotificationRequest(stranger, null);

        Throwable failure = catchThrowable(() -> controller.test(admin, request, null));

        assertThat(Fixtures.status(failure)).isEqualTo(404);
        assertThat(Fixtures.code(failure)).isEqualTo("user.not-found");
        assertThat(inbox.entries).isEmpty();
    }

    @Test
    void aKeyThatIsNotAnIdempotencyKeyIsRefused() {
        Throwable failure = catchThrowable(() -> controller.test(admin, null, "not a key"));

        assertThat(failure).isInstanceOf(ValidationFailedException.class);
        assertThat(inbox.entries).isEmpty();
    }

    @Test
    void theSameRequestWithTheSameKeyGetsTheFirstAnswerAndMakesNothingNew() {
        ResponseEntity<NotificationResponse> first = controller.test(admin, null, KEY);
        ResponseEntity<NotificationResponse> second = controller.test(admin, null, KEY);

        assertThat(second.getStatusCode().value()).isEqualTo(201);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(inbox.entries).hasSize(1);
    }

    @Test
    void theSameKeyForAnotherRequestIsRefused() {
        controller.test(admin, new TestNotificationRequest(null, "one"), KEY);

        TestNotificationRequest another = new TestNotificationRequest(null, "two");

        Throwable failure = catchThrowable(() -> controller.test(admin, another, KEY));

        assertThat(Fixtures.status(failure)).isEqualTo(409);
        assertThat(Fixtures.code(failure)).isEqualTo("idempotency.key-reused");
        assertThat(inbox.entries).hasSize(1);
    }

    @Test
    void aFailedRequestGivesTheKeyBackAndTheRetryWorks() {
        TestNotificationRequest request = new TestNotificationRequest(Fixtures.BOB, null);
        users.down = true;
        Throwable failure = catchThrowable(() -> controller.test(admin, request, KEY));
        users.down = false;

        ResponseEntity<NotificationResponse> retry = controller.test(admin, request, KEY);

        assertThat(Fixtures.status(failure)).isEqualTo(503);
        assertThat(retry.getStatusCode().value()).isEqualTo(201);
        assertThat(inbox.entries).hasSize(1);
    }

    @Test
    void theCallerIsNotLookedUpInAccount() {
        users.down = true;

        ResponseEntity<NotificationResponse> answer = controller.test(admin, null, null);

        assertThat(answer.getStatusCode().value()).isEqualTo(201);
    }
}
