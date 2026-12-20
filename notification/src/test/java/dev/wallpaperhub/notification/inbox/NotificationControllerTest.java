package dev.wallpaperhub.notification.inbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import tools.jackson.databind.json.JsonMapper;

/** The HTTP layer of the inbox: the parameters that are refused and the status codes (the service has its own test). */
class NotificationControllerTest {

    private FakeInboxStore store;
    private InboxService service;
    private NotificationController controller;
    private Authentication alice;

    @BeforeEach
    void setUp() {
        store = new FakeInboxStore();
        service = new InboxService(store, JsonMapper.builder().build(), Fixtures.clock());
        controller = new NotificationController(service);
        alice = new UsernamePasswordAuthenticationToken(Fixtures.ALICE, null, List.of());
    }

    private static List<String> fields(Throwable failure) {
        ValidationFailedException e = (ValidationFailedException) failure;
        return e.issues().stream().map(Issue::field).toList();
    }

    @Test
    void listsWithTheDefaults() {
        service.add(Fixtures.ALICE, NotificationType.TEST, "one", "b", Map.of());

        NotificationPageResponse page = controller.list(alice, 0, 20, null, null);

        assertThat(page.items()).hasSize(1);
        assertThat(page.size()).isEqualTo(20);
    }

    @Test
    void theUnreadParameterFilters() {
        NotificationResponse one = service.add(Fixtures.ALICE, NotificationType.TEST, "one", "b", Map.of());
        service.add(Fixtures.ALICE, NotificationType.TEST, "two", "b", Map.of());
        controller.markRead(alice, one.id());

        assertThat(controller.list(alice, 0, 20, null, true).items()).hasSize(1);
        assertThat(controller.list(alice, 0, 20, null, false).items()).hasSize(1);
        assertThat(controller.list(alice, 0, 20, null, null).items()).hasSize(2);
    }

    @Test
    void aPageSizeAboveTheMaximumIsRefusedNotClamped() {
        Throwable failure = catchThrowable(() -> controller.list(alice, 0, 101, null, null));

        assertThat(Fixtures.status(failure)).isEqualTo(400);
        assertThat(Fixtures.code(failure)).isEqualTo("pagination.size-too-large");
    }

    @Test
    void namesEveryParameterThatIsWrong() {
        Throwable failure = catchThrowable(() -> controller.list(alice, -1, 0, null, null));

        assertThat(fields(failure)).containsExactlyInAnyOrder("page", "size");
    }

    @Test
    void aSortThatIsNotAllowedIsRefused() {
        Throwable failure = catchThrowable(() -> controller.list(alice, 0, 20, "title,asc", null));

        assertThat(Fixtures.status(failure)).isEqualTo(400);
        assertThat(Fixtures.code(failure)).isEqualTo("pagination.sort-not-allowed");
    }

    @Test
    void bothSortsAreAccepted() {
        for (String sort : List.of("createdAt,desc", "createdAt,asc")) {
            assertThat(controller.list(alice, 0, 20, sort, null).items()).isEmpty();
        }
    }

    @Test
    void markReadAnswers204AndThen404ForAnUnknownEntry() {
        NotificationResponse one = service.add(Fixtures.ALICE, NotificationType.TEST, "one", "b", Map.of());

        ResponseEntity<Void> done = controller.markRead(alice, one.id());
        Throwable unknown = catchThrowable(() -> controller.markRead(alice, Fixtures.id(1)));

        assertThat(done.getStatusCode().value()).isEqualTo(204);
        assertThat(Fixtures.status(unknown)).isEqualTo(404);
    }

    @Test
    void aSubjectThatIsNotAUserIdHasNoInbox() {
        Authentication nobody = new UsernamePasswordAuthenticationToken("not-a-uuid", null, List.of());

        Throwable failure = catchThrowable(() -> controller.list(nobody, 0, 20, null, null));

        assertThat(Fixtures.status(failure)).isEqualTo(403);
    }
}
