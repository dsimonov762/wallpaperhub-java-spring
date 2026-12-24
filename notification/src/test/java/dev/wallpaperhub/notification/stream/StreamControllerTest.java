package dev.wallpaperhub.notification.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.inbox.FakeInboxStore;
import dev.wallpaperhub.notification.inbox.InboxService;
import dev.wallpaperhub.notification.inbox.NotificationResponse;
import dev.wallpaperhub.notification.inbox.NotificationType;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.problem.AppException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The SSE stream and its tickets with the parts that need Redis replaced by fakes (the Redis parts have their own tests). */
class StreamControllerTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    private FakeStreamParts.Tickets tickets;
    private FakeStreamParts.Leases leases;
    private FakeStreamParts.Live live;
    private FakeInboxStore store;
    private InboxService inbox;
    private NotificationStreams streams;
    private final CountingGauge gauge = new CountingGauge();
    private StreamController controller;
    private MockMvc mvc;
    private ScheduledExecutorService scheduler;
    private Authentication alice;

    @BeforeEach
    void setUp() {
        alice = new UsernamePasswordAuthenticationToken(Fixtures.ALICE, null, List.of());
        build(Duration.ofSeconds(15));
    }

    @AfterEach
    void tearDown() {
        streams.closeAll();
        scheduler.shutdownNow();
    }

    private void build(Duration heartbeat) {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        tickets = new FakeStreamParts.Tickets();
        leases = new FakeStreamParts.Leases();
        live = new FakeStreamParts.Live();
        store = new FakeInboxStore();
        inbox = new InboxService(store, mapper, Fixtures.tickingClock());
        scheduler = Executors.newScheduledThreadPool(1);
        StreamProperties properties =
                new StreamProperties(heartbeat, Duration.ofSeconds(45), Duration.ofSeconds(30), 3, 100);
        Messages messages = Messages.load(mapper);
        streams = new NotificationStreams(
                properties, leases, live, inbox, mapper, messages, Fixtures.clock(), scheduler, gauge);
        controller = new StreamController(tickets, streams, properties);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    private MvcResult open(Authentication principal, String ticket, String lastEventId) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/v1/notifications/stream");
        if (principal != null) {
            request.principal(principal);
        }
        if (ticket != null) {
            request.param("ticket", ticket);
        }
        if (lastEventId != null) {
            request.header("Last-Event-ID", lastEventId);
        }
        return mvc.perform(request).andExpect(request().asyncStarted()).andReturn();
    }

    private static String content(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString();
    }

    /** Makes an entry and publishes its frame, as {@code create-notification.lua} does. */
    private NotificationResponse arrives(String userId, String title) {
        NotificationResponse made = inbox.add(userId, NotificationType.TEST, title, "body", Map.of());
        live.publish(userId, store.frames.get(store.frames.size() - 1));
        return made;
    }

    @Test
    void aTicketIsIssuedForTheCallerAndNamesItsLifetime() {
        ResponseEntity<StreamTicketResponse> response = controller.createTicket(alice);

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        StreamTicketResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.expiresInSeconds()).isEqualTo(30);
        assertThat(tickets.issued).containsEntry(body.ticket(), Fixtures.ALICE);
    }

    @Test
    void theStreamIsServedAsAnEventStreamThatIsNotBuffered() throws Exception {
        MvcResult result = open(alice, null, null);

        MockHttpServletResponse response = result.getResponse();
        assertThat(response.getContentType()).startsWith("text/event-stream");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-cache");
        assertThat(response.getHeader("X-Accel-Buffering")).isEqualTo("no");
        assertThat(streams.openConnections()).isEqualTo(1);
    }

    @Test
    void aNewEntryArrivesAsANotificationEventWithItsIdAndData() throws Exception {
        MvcResult result = open(alice, null, null);

        NotificationResponse made = arrives(Fixtures.ALICE, "Hello");

        List<Map<String, String>> events = SseEvents.named(content(result), "notification");
        assertThat(events).hasSize(1);
        assertThat(events.get(0)).containsEntry("id", made.id());
        JsonNode data = mapper.readTree(events.get(0).get("data"));
        assertThat(data.get("id").asString()).isEqualTo(made.id());
        assertThat(data.get("title").asString()).isEqualTo("Hello");
        assertThat(data.get("read").asBoolean()).isFalse();
    }

    @Test
    void theResponseStartsAtOnceWithAComment() throws Exception {
        MvcResult result = open(alice, null, null);

        assertThat(content(result)).startsWith(":").contains("connected");
        assertThat(SseEvents.parse(content(result))).isEmpty();
    }

    @Test
    void whatIsMeantForAnotherUserDoesNotArrive() throws Exception {
        MvcResult result = open(alice, null, null);

        arrives(Fixtures.BOB, "for Bob");

        assertThat(SseEvents.ids(content(result))).isEmpty();
    }

    @Test
    void aReconnectGetsWhatItMissedInOrderAndThenWhatIsNew() throws Exception {
        NotificationResponse first = inbox.add(Fixtures.ALICE, NotificationType.TEST, "one", "b", Map.of());
        NotificationResponse second = inbox.add(Fixtures.ALICE, NotificationType.TEST, "two", "b", Map.of());
        NotificationResponse third = inbox.add(Fixtures.ALICE, NotificationType.TEST, "three", "b", Map.of());

        MvcResult result = open(alice, null, first.id());
        NotificationResponse fourth = arrives(Fixtures.ALICE, "four");

        assertThat(SseEvents.ids(content(result))).containsExactly(second.id(), third.id(), fourth.id());
    }

    @Test
    void anEntryThatWasReplayedIsNotSentAgainWhenItsFrameArrivesLate() throws Exception {
        NotificationResponse first = inbox.add(Fixtures.ALICE, NotificationType.TEST, "one", "b", Map.of());
        NotificationResponse second = inbox.add(Fixtures.ALICE, NotificationType.TEST, "two", "b", Map.of());

        MvcResult result = open(alice, null, first.id());
        live.publish(Fixtures.ALICE, store.frames.get(1));

        assertThat(SseEvents.ids(content(result))).containsExactly(second.id());
    }

    @Test
    void aLastEventIdThatTheInboxDoesNotKnowReplaysTheNewestEntries() throws Exception {
        NotificationResponse first = inbox.add(Fixtures.ALICE, NotificationType.TEST, "one", "b", Map.of());
        NotificationResponse second = inbox.add(Fixtures.ALICE, NotificationType.TEST, "two", "b", Map.of());

        MvcResult result = open(alice, null, "ntf_00000000000000000000000000");

        assertThat(SseEvents.ids(content(result))).containsExactly(first.id(), second.id());
    }

    @Test
    void withoutALastEventIdNothingIsReplayed() throws Exception {
        inbox.add(Fixtures.ALICE, NotificationType.TEST, "old", "b", Map.of());

        MvcResult result = open(alice, null, null);

        assertThat(SseEvents.ids(content(result))).isEmpty();
    }

    @Test
    void aHeartbeatWithTheTimeAndNoIdComesEveryPeriodAndRenewsTheLease() throws Exception {
        build(Duration.ofMillis(40));

        MvcResult result = open(alice, null, null);

        Eventually.until("a heartbeat", () -> leases.renewed.get() > 0);
        List<Map<String, String>> beats = SseEvents.named(content(result), "heartbeat");
        assertThat(beats).isNotEmpty();
        assertThat(beats.get(0)).doesNotContainKey("id");
        assertThat(mapper.readTree(beats.get(0).get("data")).get("time").asString())
                .isEqualTo("2026-12-01T10:00:00Z");
    }

    @Test
    void aRedisThatStopsAnsweringEndsTheStreamWithAnErrorEvent() throws Exception {
        build(Duration.ofMillis(40));
        MvcResult result = open(alice, null, null);

        leases.down.set(true);

        Eventually.until(
                "the error event",
                () -> !SseEvents.named(contentOrEmpty(result), "error").isEmpty());
        JsonNode problem =
                mapper.readTree(SseEvents.named(content(result), "error").get(0).get("data"));
        assertThat(problem.get("status").asInt()).isEqualTo(503);
        assertThat(problem.get("code").asString()).isEqualTo("upstream.unavailable");
        assertThat(problem.get("type").asString()).endsWith("/upstream-unavailable");
        Eventually.until("the connection is closed", () -> streams.openConnections() == 0);
        assertThat(live.subscribers(Fixtures.ALICE)).isZero();
    }

    private static String contentOrEmpty(MvcResult result) {
        try {
            return content(result);
        } catch (Exception e) {
            return "";
        }
    }

    @Test
    void closingGivesTheLeaseAndTheSubscriptionBack() throws Exception {
        open(alice, null, null);
        assertThat(leases.held).hasSize(1);
        assertThat(live.subscribers(Fixtures.ALICE)).isEqualTo(1);

        streams.closeAll();

        assertThat(leases.held).isEmpty();
        assertThat(live.subscribers(Fixtures.ALICE)).isZero();
        assertThat(streams.openConnections()).isZero();
    }

    @Test
    void theGaugeCountsAStreamWhenItOpensAndWhenItEnds() throws Exception {
        open(alice, null, null);
        open(alice, null, null);
        assertThat(gauge.open()).isEqualTo(2);

        streams.closeAll();

        assertThat(gauge.opened).hasValue(2);
        assertThat(gauge.closed).hasValue(2);
    }

    @Test
    void aUserWhoHasThreeStreamsAlreadyGetsTooManyConnections() {
        leases.refuse = true;
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/notifications/stream");

        assertThatThrownBy(() -> controller.stream(alice, null, null, request, new MockHttpServletResponse()))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(429);
                    assertThat(e.code()).isEqualTo("stream.too-many-connections");
                    assertThat(e.args()).containsEntry("max", 3);
                });
        assertThat(live.subscribers(Fixtures.ALICE)).isZero();
    }

    @Test
    void aTicketOpensTheStreamOfItsUserAndWorksOnce() throws Exception {
        String ticket = tickets.issue(Fixtures.ALICE);

        MvcResult result = open(null, ticket, null);
        NotificationResponse made = arrives(Fixtures.ALICE, "by ticket");

        assertThat(SseEvents.ids(content(result))).containsExactly(made.id());
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/notifications/stream");
        assertThatThrownBy(() -> controller.stream(null, ticket, null, request, new MockHttpServletResponse()))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(401);
                    assertThat(e.code()).isEqualTo("stream.ticket-invalid");
                });
    }

    @Test
    void aTicketThatIsNotKnownIsRefused() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/notifications/stream");

        assertThatThrownBy(() -> controller.stream(null, "nope", null, request, new MockHttpServletResponse()))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(401);
                    assertThat(e.code()).isEqualTo("stream.ticket-invalid");
                });
        assertThat(leases.held).isEmpty();
    }

    @Test
    void neitherATokenNorATicketIsUnauthorized() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/notifications/stream");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatThrownBy(() -> controller.stream(null, null, null, request, response))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(401);
                    assertThat(e.slug()).isEqualTo("unauthorized");
                });
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
    }

    @Test
    void theTokenWinsOverATicketThatIsAlsoSent() throws Exception {
        String bobs = tickets.issue(Fixtures.BOB);

        MvcResult result = open(alice, bobs, null);
        arrives(Fixtures.BOB, "for Bob");

        assertThat(SseEvents.ids(content(result))).isEmpty();
        assertThat(tickets.issued).containsKey(bobs);
    }
}
