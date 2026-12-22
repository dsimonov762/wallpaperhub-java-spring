package dev.wallpaperhub.notification.inbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.notification.Fixtures;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The inbox on an {@link InboxStore} in memory: what an entry looks like, paging, reading, and the frame for the open streams. */
class InboxServiceTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private FakeInboxStore store;
    private InboxService service;

    @BeforeEach
    void setUp() {
        store = new FakeInboxStore();
        service = new InboxService(store, JSON, Fixtures.clock());
    }

    /** A service whose clock is {@code minutes} after the fixed one, so that entries differ in time. */
    private InboxService at(int minutes) {
        Clock clock = Clock.fixed(Fixtures.NOW.plus(Duration.ofMinutes(minutes)), ZoneOffset.UTC);
        return new InboxService(store, JSON, clock);
    }

    @Test
    void anAddedEntryIsUnreadAndCarriesItsData() {
        NotificationResponse added = service.add(
                Fixtures.ALICE,
                NotificationType.WALLPAPER_PUBLISHED,
                "Wallpaper published",
                "“Misty Pines” is now published.",
                Map.of("wallpaperId", "wp_01HXZ3R2M7P4T9W1E5Y8A0C3DF"));

        assertThat(added.id()).matches("ntf_[0-9A-HJKMNP-TV-Z]{26}");
        assertThat(added.read()).isFalse();
        assertThat(added.readAt()).isNull();
        assertThat(added.createdAt()).isEqualTo(Fixtures.NOW);
        assertThat(added.data()).containsEntry("wallpaperId", "wp_01HXZ3R2M7P4T9W1E5Y8A0C3DF");
        assertThat(store.entries).hasSize(1);
        assertThat(store.entries.get(0).userId()).isEqualTo(Fixtures.ALICE);
    }

    @Test
    void anEntryIsStampedInMillisecondsSoThatAReplayAndTheLiveFrameAgree() {
        Instant precise = Fixtures.NOW.plusNanos(123_456_789);
        InboxService exact = new InboxService(store, JSON, Clock.fixed(precise, ZoneOffset.UTC));

        NotificationResponse added = exact.add(Fixtures.ALICE, NotificationType.TEST, "t", "b", Map.of());

        assertThat(added.createdAt()).isEqualTo(Fixtures.NOW.plusMillis(123));
        assertThat(JSON.readTree(store.frames.get(0))
                        .get("data")
                        .get("createdAt")
                        .asString())
                .isEqualTo("2026-12-01T10:00:00.123Z");
    }

    @Test
    void theStreamsGetAFrameWithTheEntryAsItsData() {
        NotificationResponse added = service.add(Fixtures.ALICE, NotificationType.TEST, "t", "b", Map.of());

        JsonNode frame = JSON.readTree(store.frames.get(0));

        assertThat(frame.get("event").asString()).isEqualTo("notification");
        assertThat(frame.get("id").asString()).isEqualTo(added.id());
        assertThat(frame.at("/data/id").asString()).isEqualTo(added.id());
        assertThat(frame.at("/data/type").asString()).isEqualTo("TEST");
        assertThat(frame.at("/data/read").asBoolean()).isFalse();
    }

    @Test
    void theInboxIsNewestFirstAndOnlyTheUsersOwn() {
        NotificationResponse first = at(0).add(Fixtures.ALICE, NotificationType.TEST, "one", "b", Map.of());
        NotificationResponse second = at(1).add(Fixtures.ALICE, NotificationType.TEST, "two", "b", Map.of());
        at(2).add(Fixtures.BOB, NotificationType.TEST, "bobs", "b", Map.of());

        NotificationPageResponse page = service.list(Fixtures.ALICE, null, NotificationSort.NEWEST, 0, 20);
        NotificationPageResponse oldest = service.list(Fixtures.ALICE, null, NotificationSort.OLDEST, 0, 20);

        assertThat(page.items()).extracting(NotificationResponse::id).containsExactly(second.id(), first.id());
        assertThat(oldest.items()).extracting(NotificationResponse::id).containsExactly(first.id(), second.id());
        assertThat(page.totalItems()).isEqualTo(2);
    }

    @Test
    void pagesCarryTheNumbersOfThePagination() {
        for (int minute = 0; minute < 5; minute++) {
            at(minute).add(Fixtures.ALICE, NotificationType.TEST, "n" + minute, "b", Map.of());
        }

        NotificationPageResponse last = service.list(Fixtures.ALICE, null, NotificationSort.NEWEST, 2, 2);

        assertThat(last.items()).extracting(NotificationResponse::title).containsExactly("n0");
        assertThat(last.page()).isEqualTo(2);
        assertThat(last.size()).isEqualTo(2);
        assertThat(last.totalItems()).isEqualTo(5);
        assertThat(last.totalPages()).isEqualTo(3);
    }

    @Test
    void markingReadMovesAnEntryFromTheUnreadToTheReadOnes() {
        NotificationResponse one = at(0).add(Fixtures.ALICE, NotificationType.TEST, "one", "b", Map.of());
        at(1).add(Fixtures.ALICE, NotificationType.TEST, "two", "b", Map.of());

        at(5).markRead(Fixtures.ALICE, one.id());

        List<String> unread = titles(service.list(Fixtures.ALICE, true, NotificationSort.NEWEST, 0, 20));
        List<String> read = titles(service.list(Fixtures.ALICE, false, NotificationSort.NEWEST, 0, 20));
        assertThat(unread).containsExactly("two");
        assertThat(read).containsExactly("one");
        assertThat(store.entries.get(0).readAt()).isEqualTo(Instant.parse("2026-12-01T10:05:00Z"));
    }

    @Test
    void markingReadAgainChangesNothing() {
        NotificationResponse one = at(0).add(Fixtures.ALICE, NotificationType.TEST, "one", "b", Map.of());
        at(5).markRead(Fixtures.ALICE, one.id());

        at(9).markRead(Fixtures.ALICE, one.id());

        assertThat(store.entries.get(0).readAt()).isEqualTo(Instant.parse("2026-12-01T10:05:00Z"));
    }

    @Test
    void anEntryOfSomebodyElseAndAnUnknownOneAreTheSame404() {
        NotificationResponse bobs = service.add(Fixtures.BOB, NotificationType.TEST, "bobs", "b", Map.of());

        Throwable other = catchThrowable(() -> service.markRead(Fixtures.ALICE, bobs.id()));
        Throwable unknown = catchThrowable(() -> service.markRead(Fixtures.ALICE, Fixtures.id(7)));
        Throwable malformed = catchThrowable(() -> service.markRead(Fixtures.ALICE, "not-an-id"));

        for (Throwable failure : List.of(other, unknown, malformed)) {
            assertThat(Fixtures.status(failure)).isEqualTo(404);
            assertThat(Fixtures.code(failure)).isEqualTo("notification.not-found");
        }
        assertThat(store.entries.get(0).read()).isFalse();
    }

    private static List<String> titles(NotificationPageResponse page) {
        return page.items().stream().map(NotificationResponse::title).toList();
    }
}
