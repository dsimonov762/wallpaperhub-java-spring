package dev.wallpaperhub.notification.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.RedisSupport;
import dev.wallpaperhub.notification.inbox.InboxService;
import dev.wallpaperhub.notification.inbox.NotificationResponse;
import dev.wallpaperhub.notification.inbox.NotificationType;
import dev.wallpaperhub.notification.inbox.RedisInboxStore;
import dev.wallpaperhub.platform.i18n.Messages;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

/**
 * All of it on a real Redis: an entry made by {@link InboxService} is published by {@code create-notification.lua}, forwarded by
 * the live channel and written to the stream; a reconnect replays from the real inbox; the fourth connection is refused.
 */
@EnabledIf("dev.wallpaperhub.notification.RedisSupport#dockerAvailable")
class StreamOnRedisTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    private RedisMessageListenerContainer container;
    private ScheduledExecutorService scheduler;
    private NotificationStreams streams;
    private InboxService inbox;
    private MockMvc mvc;
    private Authentication alice;

    @BeforeEach
    void setUp() throws Exception {
        StringRedisTemplate redis = RedisSupport.freshRedis();
        container = new RedisMessageListenerContainer();
        container.setConnectionFactory(redis.getConnectionFactory());
        container.afterPropertiesSet();
        container.start();
        scheduler = Executors.newScheduledThreadPool(1);
        RedisInboxStore store = new RedisInboxStore(redis, mapper, 500, Duration.ofDays(90));
        inbox = new InboxService(store, mapper, Fixtures.tickingClock());
        StreamProperties properties =
                new StreamProperties(Duration.ofSeconds(15), Duration.ofSeconds(45), Duration.ofSeconds(30), 3, 100);
        streams = new NotificationStreams(
                properties,
                new RedisConnectionLeases(redis),
                new RedisLiveChannel(container),
                inbox,
                mapper,
                Messages.load(mapper),
                Fixtures.clock(),
                scheduler,
                ConnectionGauge.NONE);
        TicketStore tickets = new RedisTicketStore(redis, Duration.ofSeconds(30));
        StreamController controller = new StreamController(tickets, streams, properties);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
        alice = new UsernamePasswordAuthenticationToken(Fixtures.ALICE, null, List.of());
    }

    @AfterEach
    void tearDown() throws Exception {
        streams.closeAll();
        scheduler.shutdownNow();
        container.destroy();
    }

    private MvcResult open(String lastEventId) throws Exception {
        MockHttpServletRequestBuilder request =
                get("/api/v1/notifications/stream").principal(alice);
        if (lastEventId != null) {
            request.header("Last-Event-ID", lastEventId);
        }
        return mvc.perform(request).andExpect(request().asyncStarted()).andReturn();
    }

    private static String content(MvcResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Makes entries until the stream has one of them: the subscription of the container is made on another thread, and
     * a frame needs a moment to arrive, so the entry that was made last is not the one to wait for.
     */
    private NotificationResponse addUntilSeen(MvcResult result, String title) {
        List<NotificationResponse> made = new ArrayList<>();
        Eventually.until("an entry in the stream", () -> {
            made.add(inbox.add(Fixtures.ALICE, NotificationType.TEST, title, "body", Map.of()));
            List<String> seen = SseEvents.ids(content(result));
            return made.stream().anyMatch(entry -> seen.contains(entry.id()));
        });
        List<String> seen = SseEvents.ids(content(result));
        return made.stream()
                .filter(entry -> seen.contains(entry.id()))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void anEntryThatIsMadeIsPushedToTheOpenStream() throws Exception {
        MvcResult result = open(null);

        NotificationResponse made = addUntilSeen(result, "pushed");

        var event = SseEvents.named(content(result), "notification").stream()
                .filter(e -> made.id().equals(e.get("id")))
                .findFirst()
                .orElseThrow();
        assertThat(mapper.readTree(event.get("data")).get("title").asString()).isEqualTo("pushed");
    }

    @Test
    void aReconnectReplaysFromTheRealInbox() throws Exception {
        NotificationResponse first = inbox.add(Fixtures.ALICE, NotificationType.TEST, "one", "b", Map.of());
        NotificationResponse second = inbox.add(Fixtures.ALICE, NotificationType.TEST, "two", "b", Map.of());
        NotificationResponse third = inbox.add(Fixtures.ALICE, NotificationType.TEST, "three", "b", Map.of());

        MvcResult result = open(first.id());

        assertThat(SseEvents.ids(content(result))).containsExactly(second.id(), third.id());
    }

    @Test
    void theFourthConnectionOfAUserIsRefused() throws Exception {
        open(null);
        open(null);
        open(null);

        MockHttpServletRequestBuilder fourth =
                get("/api/v1/notifications/stream").principal(alice);
        assertThatThrownBy(() -> mvc.perform(fourth)).hasRootCauseMessage("stream.too-many-connections");
        assertThat(streams.openConnections()).isEqualTo(3);
    }
}
