package dev.wallpaperhub.account.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.wallpaperhub.account.audit.AuditWriter;
import dev.wallpaperhub.account.cache.CacheStore;
import dev.wallpaperhub.account.media.MediaAsset;
import dev.wallpaperhub.account.media.MediaClient;
import dev.wallpaperhub.account.metrics.AccountMetrics;
import dev.wallpaperhub.account.outbox.OutboxWriter;
import dev.wallpaperhub.platform.problem.AppException;
import io.opentelemetry.api.OpenTelemetry;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Avatar and banner on a real PostgreSQL (V1 and V2 of contracts/db-schema) with a media-service that is a fake: what is verified,
 * what is stored, which events and audit rows are written, and that a refused or failed verification changes nothing.
 */
@SpringBootTest(
        classes = ProfileImagesTest.TestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "spring.jpa.hibernate.ddl-auto=validate",
            "spring.application.name=account-test",
            "spring.grpc.server.port=0",
            "spring.data.redis.host=localhost",
            "spring.data.redis.port=6379"
        })
@EnabledIf("dev.wallpaperhub.account.user.PostgresSupport#dockerAvailable")
class ProfileImagesTest {

    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String PICTURE = "ast_01HXZ3Q8K5N2V7B9C4D6F8G0JM";
    private static final String OTHER = "ast_01HXZ3Q8K5N2V7B9C4D6F8G0JN";
    private static final String URL_512 = "http://cdn/a/512.webp";
    private static final String TOKEN = "Bearer the-callers-token";

    /** media-service: the assets it knows, and a failure to throw instead of answering. */
    static final class FakeMedia implements MediaClient {
        final Map<String, MediaAsset> assets = new HashMap<>();
        final List<String> authorizations = new ArrayList<>();
        AppException failure;

        @Override
        public MediaAsset asset(String assetId, String authorization) {
            authorizations.add(authorization);
            if (failure != null) {
                throw failure;
            }
            MediaAsset asset = assets.get(assetId);
            if (asset == null) {
                throw AppException.notFound("media.asset-not-found");
            }
            return asset;
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import({UserService.class, UserCache.class, OutboxWriter.class, AuditWriter.class, ProfileImages.class})
    static class TestConfig {

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        AccountMetrics metrics() {
            return new AccountMetrics(OpenTelemetry.noop());
        }

        @Bean
        FakeMedia media() {
            return new FakeMedia();
        }

        @Bean
        CacheStore noCache() {
            return new CacheStore() {
                @Override
                public Optional<String> get(String key) {
                    return Optional.empty();
                }

                @Override
                public void set(String key, String value, Duration ttl) {}

                @Override
                public void delete(String key) {}
            };
        }
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @Autowired
    private ProfileImages images;

    @Autowired
    private UserService service;

    @Autowired
    private FakeMedia media;

    @Autowired
    private JdbcClient jdbc;

    private static MediaAsset ready(String id, String purpose) {
        return new MediaAsset(
                id,
                ALICE.toString(),
                purpose,
                "READY",
                List.of(
                        new MediaAsset.Variant("48", "http://cdn/a/48.webp", 48, 48),
                        new MediaAsset.Variant("512", URL_512, 512, 512),
                        new MediaAsset.Variant("128", "http://cdn/a/128.webp", 128, 128)));
    }

    private static MediaAsset processing(String id, String purpose) {
        return new MediaAsset(id, ALICE.toString(), purpose, "PROCESSING", List.of());
    }

    @BeforeEach
    void seed() {
        clean();
        media.failure = null;
        media.assets.clear();
        media.authorizations.clear();
        jdbc.sql("""
                        insert into users (id, username, email, display_name)
                        values (:id, 'alice', 'alice@example.com', 'Alice')
                        """).param("id", ALICE).update();
    }

    @AfterEach
    void clean() {
        jdbc.sql("delete from outbox_event").update();
        jdbc.sql("delete from audit_log").update();
        jdbc.sql("delete from users").update();
    }

    private long count(String table) {
        return jdbc.sql("select count(*) from " + table).query(Long.class).single();
    }

    private void assertNothingWritten(long version) {
        assertThat(count("outbox_event")).isZero();
        assertThat(count("audit_log")).isZero();
        UserEntity user = service.get(ALICE);
        assertThat(user.getAvatarAssetId()).isNull();
        assertThat(user.getBannerAssetId()).isNull();
        assertThat(user.getVersion()).isEqualTo(version);
    }

    private static void assertProblem(Runnable call, int status, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(AppException.class, e -> {
            assertThat(e.status()).isEqualTo(status);
            assertThat(e.code()).isEqualTo(code);
        });
    }

    @Test
    void anAvatarIsStoredWithTheUrlOfItsLargestVariantAndAnEventIsWritten() {
        media.assets.put(PICTURE, ready(PICTURE, "AVATAR"));

        UserEntity user = images.set(ALICE, ImageKind.AVATAR, PICTURE, null, TOKEN);

        assertThat(user.getAvatarAssetId()).isEqualTo(PICTURE);
        assertThat(user.getAvatarUrl()).isEqualTo(URL_512);
        assertThat(user.getVersion()).isEqualTo(1);
        assertThat(media.authorizations).containsExactly(TOKEN); // the caller's own token went to media

        UserView view = service.view(ALICE);
        assertThat(view.user().avatarUrl()).isEqualTo(URL_512);
        assertThat(view.user().avatarAssetId()).isEqualTo(PICTURE);

        Map<String, Object> event = jdbc.sql(
                        "select topic, payload ->> 'avatarUrl' as avatar_url, payload ->> 'userId' as user_id from outbox_event")
                .query()
                .singleRow();
        assertThat(event)
                .containsEntry("topic", "account.user.profile-updated.v1")
                .containsEntry("avatar_url", URL_512)
                .containsEntry("user_id", ALICE.toString());
        Map<String, Object> audit = jdbc.sql("select action, cast(after as text) as after from audit_log")
                .query()
                .singleRow();
        assertThat(audit).containsEntry("action", "AVATAR_CHANGED");
        assertThat((String) audit.get("after")).contains(PICTURE);
    }

    @Test
    void anAssetThatIsStillProcessingIsLinkedWithoutAUrl() {
        media.assets.put(PICTURE, processing(PICTURE, "AVATAR"));

        UserEntity user = images.set(ALICE, ImageKind.AVATAR, PICTURE, null, TOKEN);

        assertThat(user.getAvatarAssetId()).isEqualTo(PICTURE);
        assertThat(user.getAvatarUrl()).isNull();
        assertThat(jdbc.sql("select jsonb_typeof(payload -> 'avatarUrl') from outbox_event")
                        .query(String.class)
                        .single())
                .isEqualTo("null");
    }

    @Test
    void theSameAssetAgainChangesNothingUntilItsUrlIsKnown() {
        media.assets.put(PICTURE, processing(PICTURE, "AVATAR"));
        images.set(ALICE, ImageKind.AVATAR, PICTURE, null, TOKEN);

        UserEntity same = images.set(ALICE, ImageKind.AVATAR, PICTURE, null, TOKEN);
        assertThat(same.getVersion()).isEqualTo(1);
        assertThat(count("outbox_event")).isEqualTo(1);

        media.assets.put(PICTURE, ready(PICTURE, "AVATAR")); // media has made the variants
        UserEntity now = images.set(ALICE, ImageKind.AVATAR, PICTURE, null, TOKEN);

        assertThat(now.getAvatarUrl()).isEqualTo(URL_512);
        assertThat(now.getVersion()).isEqualTo(2);
        assertThat(count("outbox_event")).isEqualTo(2);
    }

    @Test
    void aBannerIsStoredButIsNotPartOfTheProfileUpdatedEvent() {
        media.assets.put(PICTURE, ready(PICTURE, "BANNER"));

        UserEntity user = images.set(ALICE, ImageKind.BANNER, PICTURE, null, TOKEN);

        assertThat(user.getBannerAssetId()).isEqualTo(PICTURE);
        assertThat(user.getBannerUrl()).isEqualTo(URL_512);
        assertThat(user.getAvatarAssetId()).isNull();
        assertThat(count("outbox_event")).isZero(); // the Avro schema has the avatar, not the banner
        assertThat(jdbc.sql("select action from audit_log").query(String.class).single())
                .isEqualTo("BANNER_CHANGED");
    }

    @Test
    void anAssetWithAnotherPurposeIsRefusedAndNothingChanges() {
        media.assets.put(PICTURE, ready(PICTURE, "AVATAR"));

        assertProblem(
                () -> images.set(ALICE, ImageKind.BANNER, PICTURE, null, TOKEN), 409, "media.asset-purpose-mismatch");
        assertNothingWritten(0);
    }

    @Test
    void aRejectedAssetIsRefused() {
        media.assets.put(PICTURE, new MediaAsset(PICTURE, ALICE.toString(), "AVATAR", "REJECTED", List.of()));

        assertProblem(() -> images.set(ALICE, ImageKind.AVATAR, PICTURE, null, TOKEN), 409, "media.asset-rejected");
        assertNothingWritten(0);
    }

    @Test
    void whatMediaRefusesIsPassedOnAndNothingChanges() {
        assertProblem(() -> images.set(ALICE, ImageKind.AVATAR, OTHER, null, TOKEN), 404, "media.asset-not-found");

        media.failure = AppException.forbidden("media.asset-not-owned");
        assertProblem(() -> images.set(ALICE, ImageKind.AVATAR, PICTURE, null, TOKEN), 403, "media.asset-not-owned");

        media.failure = AppException.dependencyDown("media");
        assertProblem(() -> images.set(ALICE, ImageKind.AVATAR, PICTURE, null, TOKEN), 503, "upstream.unavailable");

        assertNothingWritten(0);
    }

    @Test
    void aStaleIfMatchIsAConflictAndNothingChanges() {
        media.assets.put(PICTURE, ready(PICTURE, "AVATAR"));

        assertProblem(() -> images.set(ALICE, ImageKind.AVATAR, PICTURE, 7L, TOKEN), 409, "request.version-conflict");
        assertNothingWritten(0);

        assertThat(images.set(ALICE, ImageKind.AVATAR, PICTURE, 0L, TOKEN).getVersion())
                .isEqualTo(1);
    }

    @Test
    void anUnknownUserIsNotFoundBeforeMediaIsAsked() {
        media.assets.put(PICTURE, ready(PICTURE, "AVATAR"));

        assertProblem(
                () -> images.set(UUID.randomUUID(), ImageKind.AVATAR, PICTURE, null, TOKEN), 404, "user.not-found");
        assertThat(media.authorizations).isEmpty();
    }

    @Test
    void aNewDisplayNameKeepsTheAvatarInTheEvent() {
        media.assets.put(PICTURE, ready(PICTURE, "AVATAR"));
        images.set(ALICE, ImageKind.AVATAR, PICTURE, null, TOKEN);
        jdbc.sql("delete from outbox_event").update();

        UpdateProfileRequest request = new UpdateProfileRequest();
        request.setDisplayName("Alice B.");
        service.updateProfile(ALICE, request, null);

        // the event is a snapshot: without the URL, catalog would wipe the avatar of every wallpaper of this author
        assertThat(jdbc.sql("select payload ->> 'avatarUrl' from outbox_event")
                        .query(String.class)
                        .single())
                .isEqualTo(URL_512);
    }
}
