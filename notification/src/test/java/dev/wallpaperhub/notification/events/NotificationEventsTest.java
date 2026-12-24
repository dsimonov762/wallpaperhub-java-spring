package dev.wallpaperhub.notification.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.account.FakeUserDirectory;
import dev.wallpaperhub.notification.account.UserInfo;
import dev.wallpaperhub.notification.inbox.FakeInboxStore;
import dev.wallpaperhub.notification.inbox.InboxService;
import dev.wallpaperhub.notification.inbox.Notification;
import dev.wallpaperhub.notification.inbox.NotificationType;
import dev.wallpaperhub.notification.mail.FakeMailQueue;
import dev.wallpaperhub.notification.mail.MailComposer;
import dev.wallpaperhub.notification.mail.MailJob;
import dev.wallpaperhub.notification.preferences.FakePreferencesStore;
import dev.wallpaperhub.notification.preferences.Preferences;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.kafka.AvroEvents;
import dev.wallpaperhub.platform.kafka.SchemaById;
import dev.wallpaperhub.platform.kafka.consumer.ConsumedEvents;
import dev.wallpaperhub.platform.kafka.consumer.PermanentException;
import dev.wallpaperhub.platform.kafka.consumer.RetryableException;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.avro.Schema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * What notification does for each of its five topics, with the registry and the claim replaced and the inbox, the preferences and
 * account in memory. The texts are compared with the bundles of the contract, so a change of wording changes no test.
 */
class NotificationEventsTest {

    private static final String EVENT = "5c1a0b2e-0000-4000-8000-000000000003";
    private static final long OCCURRED = 1_796_464_800_000L;
    private static final String WALLPAPER = "wp_01HXZ3R2M7P4T9W1E5Y8A0C3DF";
    private static final String ASSET = "ast_01HXZ3R2M7P4T9W1E5Y8A0C3DF";

    private final Messages messages = Messages.load(JsonMapper.builder().build());

    private ConsumedEvents consumed;
    private FakeInboxStore inbox;
    private FakePreferencesStore preferences;
    private FakeUserDirectory users;
    private FakeMailQueue mail;
    private NotificationEvents handler;

    private static int schemaId(String topic) {
        return NotificationEvents.TOPICS.indexOf(topic) + 1;
    }

    private static SchemaById registry() {
        return id -> ContractSchemas.schema(NotificationEvents.TOPICS.get(id - 1));
    }

    @BeforeEach
    void setUp() {
        consumed = mock(ConsumedEvents.class);
        when(consumed.claim(any())).thenReturn(true);
        inbox = new FakeInboxStore();
        preferences = new FakePreferencesStore();
        users = new FakeUserDirectory().with(Fixtures.ALICE, "en");
        mail = new FakeMailQueue();
        handler = handlerWith(registry());
    }

    private NotificationEvents handlerWith(SchemaById schemas) {
        InboxService service = new InboxService(inbox, JsonMapper.builder().build(), Fixtures.clock());
        Recipients recipients = new Recipients(preferences, users);
        MailComposer composer = new MailComposer(messages, Fixtures.clock());
        return new NotificationEvents(schemas, consumed, recipients, service, preferences, messages, mail, composer);
    }

    private static byte[] encode(String topic, Map<String, Object> payload) {
        Schema schema = ContractSchemas.schema(topic);
        return AvroEvents.encode(schemaId(topic), schema, payload);
    }

    private static Map<String, Object> base() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", EVENT);
        payload.put("occurredAt", OCCURRED);
        return payload;
    }

    private static byte[] registered(String locale) {
        Map<String, Object> payload = base();
        payload.put("userId", Fixtures.ALICE);
        payload.put("username", "alice_w");
        payload.put("email", "alice@example.org");
        payload.put("locale", locale);
        return encode(NotificationEvents.REGISTERED, payload);
    }

    private static byte[] published() {
        Map<String, Object> payload = base();
        payload.put("wallpaperId", WALLPAPER);
        payload.put("authorId", Fixtures.ALICE);
        payload.put("title", "Misty Peaks");
        payload.put("category", "NATURE");
        payload.put("tags", List.of("mountain"));
        payload.put("thumbnailUrl", null);
        return encode(NotificationEvents.PUBLISHED, payload);
    }

    private static byte[] moderated(String decision) {
        Map<String, Object> payload = base();
        payload.put("wallpaperId", WALLPAPER);
        payload.put("authorId", Fixtures.ALICE);
        payload.put("title", "Misty Peaks");
        payload.put("decision", decision);
        payload.put("reason", "not a wallpaper");
        payload.put("moderatorId", Fixtures.BOB);
        return encode(NotificationEvents.MODERATED, payload);
    }

    private static byte[] rejected(String reasonCode) {
        Map<String, Object> payload = base();
        payload.put("assetId", ASSET);
        payload.put("ownerId", Fixtures.ALICE);
        payload.put("purpose", "WALLPAPER");
        payload.put("reasonCode", reasonCode);
        payload.put("detail", "internal detail");
        return encode(NotificationEvents.REJECTED, payload);
    }

    private static byte[] deleted(String userId) {
        Map<String, Object> payload = base();
        payload.put("userId", userId);
        return encode(NotificationEvents.DELETED, payload);
    }

    private Notification only() {
        assertThat(inbox.entries).hasSize(1);
        return inbox.entries.get(0);
    }

    private String text(String lang, String key, Map<String, Object> args) {
        return messages.text(lang, key, args);
    }

    @Test
    void aRegistrationMakesAWelcomeEntryInTheLanguageOfTheEvent() {
        handler.handle(NotificationEvents.REGISTERED, registered("de"), null);

        Notification entry = only();
        assertThat(entry.userId()).isEqualTo(Fixtures.ALICE);
        assertThat(entry.type()).isEqualTo(NotificationType.WELCOME);
        assertThat(entry.title()).isEqualTo(text("de", "notification.welcome.inbox-title", Map.of()));
        assertThat(entry.body()).isEqualTo(text("de", "notification.welcome.inbox-body", Map.of()));
        assertThat(entry.title()).isNotEqualTo(text("en", "notification.welcome.inbox-title", Map.of()));
        assertThat(entry.read()).isFalse();
        verify(consumed).claim(EVENT);
    }

    @Test
    void aRegionAndACaseOfTheLocaleDoNotMatter() {
        handler.handle(NotificationEvents.REGISTERED, registered("ES-mx"), null);

        assertThat(only().title()).isEqualTo(text("es", "notification.welcome.inbox-title", Map.of()));
    }

    @Test
    void aLanguageWithoutABundleGetsEnglish() {
        handler.handle(NotificationEvents.REGISTERED, registered("fr"), null);

        assertThat(only().title()).isEqualTo(text("en", "notification.welcome.inbox-title", Map.of()));
    }

    @Test
    void theLanguageTheUserChoseBeatsTheOneOfTheEvent() {
        preferences.stored.put(Fixtures.ALICE, new Preferences("es", true, true, true, 1));

        handler.handle(NotificationEvents.REGISTERED, registered("de"), null);

        assertThat(only().title()).isEqualTo(text("es", "notification.welcome.inbox-title", Map.of()));
    }

    @Test
    void aPublishedWallpaperTellsTheAuthor() {
        handler.handle(NotificationEvents.PUBLISHED, published(), null);

        Notification entry = only();
        Map<String, Object> args = Map.of("title", "Misty Peaks");
        assertThat(entry.userId()).isEqualTo(Fixtures.ALICE);
        assertThat(entry.type()).isEqualTo(NotificationType.WALLPAPER_PUBLISHED);
        assertThat(entry.title()).isEqualTo(text("en", "notification.wallpaper-published.inbox-title", args));
        assertThat(entry.body()).isEqualTo(text("en", "notification.wallpaper-published.inbox-body", args));
        assertThat(entry.body()).contains("Misty Peaks");
        assertThat(entry.data()).containsExactly(Map.entry("wallpaperId", WALLPAPER));
    }

    @Test
    void theLanguageOfAnEventWithoutOneIsTheOneOfTheProfile() {
        users.with(Fixtures.ALICE, "de");

        handler.handle(NotificationEvents.PUBLISHED, published(), null);

        Map<String, Object> args = Map.of("title", "Misty Peaks");
        assertThat(only().body()).isEqualTo(text("de", "notification.wallpaper-published.inbox-body", args));
    }

    @ParameterizedTest
    @ValueSource(strings = {"APPROVED", "REJECTED", "REMOVED"})
    void aModerationDecisionHasItsOwnText(String decision) {
        handler.handle(NotificationEvents.MODERATED, moderated(decision), null);

        Notification entry = only();
        String key = "notification.wallpaper-moderated." + decision + ".inbox-";
        Map<String, Object> args = Map.of("title", "Misty Peaks");
        assertThat(entry.type()).isEqualTo(NotificationType.WALLPAPER_MODERATED);
        assertThat(entry.title()).isEqualTo(text("en", key + "title", args));
        assertThat(entry.body()).isEqualTo(text("en", key + "body", args));
        assertThat(entry.data()).containsEntry("wallpaperId", WALLPAPER).containsEntry("decision", decision);
    }

    @Test
    void aDecisionThatHasNoTextIsPermanentAndNothingIsClaimed() {
        assertThatThrownBy(() -> handler.handle(NotificationEvents.MODERATED, moderated("UNKNOWN"), null))
                .isInstanceOf(PermanentException.class);

        verify(consumed, never()).claim(any());
        assertThat(inbox.entries).isEmpty();
    }

    @Test
    void aRejectedAssetTellsTheOwnerTheReasonInHisLanguage() {
        users.with(Fixtures.ALICE, "de");

        handler.handle(NotificationEvents.REJECTED, rejected("TOO_SMALL"), null);

        Notification entry = only();
        String reason = text("de", "media.reject-reason.TOO_SMALL", Map.of());
        Map<String, Object> args = Map.of("reason", reason);
        assertThat(entry.type()).isEqualTo(NotificationType.ASSET_REJECTED);
        assertThat(entry.body()).isEqualTo(text("de", "notification.asset-rejected.inbox-body", args));
        assertThat(entry.body()).contains(reason);
        assertThat(entry.data()).containsExactly(Map.entry("assetId", ASSET));
    }

    @Test
    void aReasonCodeWithoutATextGivesTheTextOfOther() {
        handler.handle(NotificationEvents.REJECTED, rejected("SOMETHING_NEW"), null);

        String reason = text("en", "media.reject-reason.OTHER", Map.of());
        assertThat(only().body()).contains(reason);
    }

    @Test
    void theDetailOfARejectionIsNotShownToTheUser() {
        handler.handle(NotificationEvents.REJECTED, rejected("DUPLICATE"), null);

        assertThat(only().body()).doesNotContain("internal detail");
    }

    @Test
    void aUserWhoSwitchedTheInboxOffGetsNoEntry() {
        preferences.stored.put(Fixtures.ALICE, new Preferences("en", true, false, true, 1));

        handler.handle(NotificationEvents.PUBLISHED, published(), null);

        assertThat(inbox.entries).isEmpty();
        verify(consumed).claim(EVENT);
    }

    @Test
    void aUserThatAccountDoesNotKnowGetsNoEntryAndNoRetry() {
        users.users.clear();

        handler.handle(NotificationEvents.PUBLISHED, published(), null);

        assertThat(inbox.entries).isEmpty();
    }

    @Test
    void anAccountThatDoesNotAnswerGivesTheClaimBackAndIsRetryable() {
        users.down = true;

        assertThatThrownBy(() -> handler.handle(NotificationEvents.PUBLISHED, published(), null))
                .isInstanceOf(RetryableException.class);

        verify(consumed).release(EVENT);
        assertThat(inbox.entries).isEmpty();
    }

    @Test
    void anAccountThatIsDownDoesNotMatterWhenTheEventNamesTheLanguageAndNoMailIsWanted() {
        preferences.stored.put(Fixtures.ALICE, new Preferences("en", false, true, true, 1));
        users.down = true;

        handler.handle(NotificationEvents.REGISTERED, registered("en"), null);

        assertThat(inbox.entries).hasSize(1);
    }

    @Test
    void aDeletedUserLosesTheInboxAndThePreferencesAndNobodyElse() {
        preferences.stored.put(Fixtures.ALICE, new Preferences("en", true, true, true, 1));
        preferences.stored.put(Fixtures.BOB, new Preferences("en", true, true, true, 1));
        handler.handle(NotificationEvents.PUBLISHED, published(), null);
        Notification other = new Notification(
                Fixtures.id(7),
                Fixtures.BOB,
                NotificationType.WELCOME,
                "Hi",
                "Hi",
                Map.of(),
                false,
                null,
                Fixtures.NOW);
        inbox.entries.add(other);

        handler.handle(NotificationEvents.DELETED, deleted(Fixtures.ALICE), null);

        assertThat(inbox.entries).containsExactly(other);
        assertThat(preferences.stored).containsOnlyKeys(Fixtures.BOB);
    }

    @Test
    void aSecondDeliveryIsSkipped() {
        when(consumed.claim(EVENT)).thenReturn(false);

        handler.handle(NotificationEvents.PUBLISHED, published(), null);
        handler.handle(NotificationEvents.DELETED, deleted(Fixtures.ALICE), null);

        assertThat(inbox.entries).isEmpty();
    }

    @Test
    void theEventIdHeaderIsWhatIsClaimedWhenThereIsOne() {
        handler.handle(NotificationEvents.PUBLISHED, published(), "from-the-header");

        verify(consumed).claim("from-the-header");
    }

    @Test
    void aRedisThatDoesNotAnswerForTheClaimIsRetryableAndNothingIsMade() {
        when(consumed.claim(any())).thenThrow(new IllegalStateException("redis is down"));

        assertThatThrownBy(() -> handler.handle(NotificationEvents.PUBLISHED, published(), null))
                .isInstanceOf(RetryableException.class);

        assertThat(inbox.entries).isEmpty();
    }

    @Test
    void aRegistryThatIsDownIsRetryable() {
        SchemaById down = id -> {
            throw new IOException("registry is down");
        };
        handler = handlerWith(down);

        assertThatThrownBy(() -> handler.handle(NotificationEvents.PUBLISHED, published(), null))
                .isInstanceOf(RetryableException.class);
    }

    @Test
    void bytesThatAreNotAnEventArePermanent() {
        assertThatThrownBy(() -> handler.handle(NotificationEvents.PUBLISHED, new byte[] {1, 2, 3}, null))
                .isInstanceOf(PermanentException.class);
    }

    @Test
    void aTopicThatNotificationDoesNotConsumeIsPermanent() {
        assertThatThrownBy(() -> handler.handle("account.user.profile-updated.v1", new byte[0], null))
                .isInstanceOf(PermanentException.class);
    }

    private MailJob onlyMail() {
        assertThat(mail.waiting).hasSize(1);
        return mail.waiting.values().iterator().next();
    }

    private String nameOfAlice() {
        return users.users.get(Fixtures.ALICE).displayName();
    }

    @Test
    void aRegistrationQueuesAWelcomeMailInTheLanguageOfTheEvent() {
        handler.handle(NotificationEvents.REGISTERED, registered("de"), null);

        MailJob job = onlyMail();
        Map<String, Object> args = Map.of("name", nameOfAlice());
        assertThat(job.id()).isEqualTo("eml_" + EVENT);
        assertThat(job.userId()).isEqualTo(Fixtures.ALICE);
        assertThat(job.to()).isEqualTo(users.users.get(Fixtures.ALICE).email());
        assertThat(job.subject()).isEqualTo(text("de", "notification.welcome.email-subject", args));
        assertThat(job.body()).startsWith(text("de", "email.greeting", args));
        assertThat(job.attempt()).isEqualTo(1);
    }

    @Test
    void thePublishedMailIsForTheAuthorWithTheTitle() {
        handler.handle(NotificationEvents.PUBLISHED, published(), null);

        MailJob job = onlyMail();
        Map<String, Object> args = Map.of("title", "Misty Peaks");
        assertThat(job.subject()).isEqualTo(text("en", "notification.wallpaper-published.email-subject", args));
        assertThat(job.body()).contains(text("en", "notification.wallpaper-published.email-body", args));
    }

    @Test
    void aModerationMailCarriesTheReasonAndTheEntryDoesNot() {
        handler.handle(NotificationEvents.MODERATED, moderated("REJECTED"), null);

        String line = text("en", "notification.wallpaper-moderated.reason-line", Map.of("reason", "not a wallpaper"));
        assertThat(onlyMail().body()).contains(line);
        assertThat(only().body()).doesNotContain("not a wallpaper");
    }

    @Test
    void aRejectedAssetMailHasTheReasonInTheLanguageOfTheUser() {
        users.with(Fixtures.ALICE, "es");

        handler.handle(NotificationEvents.REJECTED, rejected("TOO_SMALL"), null);

        assertThat(onlyMail().body()).contains(text("es", "media.reject-reason.TOO_SMALL", Map.of()));
        assertThat(onlyMail().body()).doesNotContain("internal detail");
    }

    @Test
    void aUserWhoSwitchedTheMailOffGetsTheEntryAndNoMail() {
        preferences.stored.put(Fixtures.ALICE, new Preferences("en", false, true, true, 1));

        handler.handle(NotificationEvents.PUBLISHED, published(), null);

        assertThat(mail.waiting).isEmpty();
        assertThat(inbox.entries).hasSize(1);
    }

    @Test
    void aUserWhoSwitchedTheInboxOffGetsTheMailAndNoEntry() {
        preferences.stored.put(Fixtures.ALICE, new Preferences("en", true, false, true, 1));

        handler.handle(NotificationEvents.PUBLISHED, published(), null);

        assertThat(mail.waiting).hasSize(1);
        assertThat(inbox.entries).isEmpty();
    }

    @Test
    void aUserWhoSwitchedBothOffCostsNoCallToAccount() {
        preferences.stored.put(Fixtures.ALICE, new Preferences("en", false, false, true, 1));
        users.down = true;

        handler.handle(NotificationEvents.PUBLISHED, published(), null);

        assertThat(mail.waiting).isEmpty();
        assertThat(inbox.entries).isEmpty();
    }

    @Test
    void theLanguageOfTheMailIsTheOneTheUserChose() {
        preferences.stored.put(Fixtures.ALICE, new Preferences("es", true, true, true, 1));

        handler.handle(NotificationEvents.REGISTERED, registered("de"), null);

        Map<String, Object> args = Map.of("name", nameOfAlice());
        assertThat(onlyMail().subject()).isEqualTo(text("es", "notification.welcome.email-subject", args));
    }

    @Test
    void aUserWithoutAnAddressGetsTheEntryAndNoMail() {
        users.users.put(Fixtures.ALICE, new UserInfo(Fixtures.ALICE, "Alice", "", "en"));

        handler.handle(NotificationEvents.PUBLISHED, published(), null);

        assertThat(mail.waiting).isEmpty();
        assertThat(inbox.entries).hasSize(1);
    }

    @Test
    void theJobIdFollowsTheEventIdSoARepeatedEventMakesOneMail() {
        handler.handle(NotificationEvents.PUBLISHED, published(), "evt-7");
        handler.handle(NotificationEvents.PUBLISHED, published(), "evt-7");

        assertThat(mail.waiting).containsOnlyKeys("eml_evt-7");
    }

    @Test
    void aMailQueueThatDoesNotAnswerIsRetryableAndNoEntryIsMade() {
        mail.down = true;

        assertThatThrownBy(() -> handler.handle(NotificationEvents.PUBLISHED, published(), null))
                .isInstanceOf(RetryableException.class);

        verify(consumed).release(EVENT);
        assertThat(inbox.entries).isEmpty();
    }

    @Test
    void anAccountThatIsDownStopsTheWelcomeMailAndIsRetryable() {
        users.down = true;

        assertThatThrownBy(() -> handler.handle(NotificationEvents.REGISTERED, registered("en"), null))
                .isInstanceOf(RetryableException.class);

        assertThat(mail.waiting).isEmpty();
    }

    @Test
    void aDeletedUserMakesNoMail() {
        handler.handle(NotificationEvents.DELETED, deleted(Fixtures.ALICE), null);

        assertThat(mail.waiting).isEmpty();
    }
}
