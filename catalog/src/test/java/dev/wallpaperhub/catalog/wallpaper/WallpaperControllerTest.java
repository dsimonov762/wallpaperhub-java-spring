package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/** The checks of the request parameters and of the caller; what is found is WallpaperServiceTest's and WallpaperStoreTest's. */
class WallpaperControllerTest {

    private FakeWallpaperStore store;
    private WallpaperController controller;
    private Authentication alice;

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        controller = new WallpaperController(new WallpaperService(store));
        alice = new UsernamePasswordAuthenticationToken(Fixtures.ALICE, null, List.of());
        store.add(Fixtures.published(1, "2026-11-01T10:00:00Z", "NATURE", List.of("forest"), Fixtures.ALICE, 3840));
        store.add(Fixtures.pending(2, Fixtures.BOB));
    }

    private WallpaperPageResponse list(int page, int size, String sort, String category, List<String> tags) {
        return controller.list(alice, page, size, sort, category, tags, null, null, null);
    }

    private static List<String> fields(Throwable failure) {
        ValidationFailedException e = (ValidationFailedException) failure;
        return e.issues().stream().map(Issue::field).toList();
    }

    @Test
    void listsWithTheDefaults() {
        WallpaperPageResponse page = list(0, 20, null, null, null);

        assertThat(page.items()).hasSize(1);
        assertThat(page.totalItems()).isEqualTo(1);
    }

    @Test
    void aPageSizeAboveTheMaximumIsRefusedNotClamped() {
        assertThatThrownBy(() -> list(0, 101, null, null, null)).isInstanceOfSatisfying(AppException.class, e -> {
            assertThat(e.status()).isEqualTo(400);
            assertThat(e.code()).isEqualTo("pagination.size-too-large");
        });
    }

    @Test
    void namesEveryParameterThatIsWrong() {
        Throwable failure = catchThrowable(() -> controller.list(
                alice, -1, 0, null, "PLANTS", List.of("Not A Tag"), "not-a-uuid", 0, 0));

        assertThat(failure).isInstanceOf(ValidationFailedException.class);
        assertThat(fields(failure))
                .containsExactlyInAnyOrder("page", "size", "category", "tag", "authorId", "minWidth", "minHeight");
    }

    @Test
    void moreThanTwentyTagFiltersAreRefused() {
        List<String> tags = Collections.nCopies(21, "tag");

        Throwable failure = catchThrowable(() -> list(0, 20, null, null, tags));

        assertThat(failure).isInstanceOf(ValidationFailedException.class);
        assertThat(fields(failure)).containsExactly("tag");
    }

    @Test
    void aSortThatIsNotAllowedIsRefused() {
        assertThatThrownBy(() -> list(0, 20, "title,asc", null, null))
                .isInstanceOfSatisfying(
                        AppException.class, e -> assertThat(e.code()).isEqualTo("pagination.sort-not-allowed"));
    }

    @Test
    void getAnswersWithTheVersionAsETag() {
        ResponseEntity<WallpaperResponse> response = controller.get(alice, Fixtures.id(1));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getETag()).isEqualTo("\"1\"");
        assertThat(response.getBody().id()).isEqualTo(Fixtures.id(1));
    }

    @Test
    void aModeratorSeesAWallpaperThatIsNotPublished() {
        Authentication moderator = new UsernamePasswordAuthenticationToken(
                "00000000-0000-4000-8000-000000000009", null, List.of(new SimpleGrantedAuthority("ROLE_MODERATOR")));

        assertThat(controller.get(moderator, Fixtures.id(2)).getBody().status()).isEqualTo("PENDING_MEDIA");
        assertThatThrownBy(() -> controller.get(alice, Fixtures.id(2)))
                .isInstanceOfSatisfying(AppException.class, e -> assertThat(e.status()).isEqualTo(404));
    }

    @Test
    void aSubjectThatIsNotAUuidIsForbidden() {
        Authentication odd = new UsernamePasswordAuthenticationToken("service-account", null, List.of());

        assertThatThrownBy(() -> controller.get(odd, Fixtures.id(1)))
                .isInstanceOfSatisfying(AppException.class, e -> assertThat(e.status()).isEqualTo(403));
    }

    @Test
    void aValidBodyIsNotImplementedYet() {
        CreateWallpaperRequest request =
                new CreateWallpaperRequest("ast_" + "0".repeat(26), "Title", null, List.of(), "NATURE");

        assertThatThrownBy(() -> controller.create(alice, request))
                .isInstanceOfSatisfying(AppException.class, e -> assertThat(e.status()).isEqualTo(501));
    }
}
