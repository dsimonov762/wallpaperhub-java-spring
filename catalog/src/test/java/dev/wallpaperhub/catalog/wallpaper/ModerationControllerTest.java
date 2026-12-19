package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/** {@code POST /wallpapers/{id}/moderation} as the controller answers it: the roles of the token, the ETag and the body. */
class ModerationControllerTest {

    private static final String MODERATOR = "00000000-0000-4000-8000-000000000009";

    private WallpaperController controller;

    @BeforeEach
    void setUp() {
        FakeWallpaperStore store = new FakeWallpaperStore();
        WallpaperService service = Fixtures.service(store);
        controller = new WallpaperController(service, Fixtures.idempotent(service), ViewCounter.NONE);
        store.add(Fixtures.published(1, "2026-11-01T10:00:00Z", "NATURE", List.of("forest"), Fixtures.ALICE, 1920));
    }

    private static Authentication with(String subject, String role) {
        return new UsernamePasswordAuthenticationToken(subject, null, List.of(new SimpleGrantedAuthority(role)));
    }

    @Test
    void aModeratorGetsTheWallpaperAfterTheDecisionWithItsNewETag() {
        Authentication moderator = with(MODERATOR, "ROLE_MODERATOR");

        ModerationRequest request = new ModerationRequest("REMOVED", "cleanup");

        ResponseEntity<WallpaperResponse> answer = controller.moderate(moderator, Fixtures.id(1), request);

        String etag = answer.getHeaders().getETag();
        assertThat(answer.getStatusCode().value()).isEqualTo(200);
        assertThat(answer.getBody().status()).isEqualTo("REMOVED");
        assertThat(etag).isEqualTo("\"2\"");
    }

    @Test
    void anAdminMayModerateToo() {
        Authentication admin = with(MODERATOR, "ROLE_ADMIN");

        ModerationRequest request = new ModerationRequest("REJECTED", null);

        ResponseEntity<WallpaperResponse> answer = controller.moderate(admin, Fixtures.id(1), request);

        assertThat(answer.getBody().status()).isEqualTo("REJECTED");
    }

    @Test
    void aPlainUserIsForbidden() {
        Authentication alice = with(Fixtures.ALICE, "ROLE_USER");

        ModerationRequest request = new ModerationRequest("REMOVED", null);

        Throwable failure = catchThrowable(() -> controller.moderate(alice, Fixtures.id(1), request));

        assertThat(Fixtures.status(failure)).isEqualTo(403);
    }
}
