package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import java.util.ArrayList;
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
    private final List<String> viewed = new ArrayList<>();

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        WallpaperService service = Fixtures.service(store);
        ViewCounter views = (wallpaperId, viewer) -> viewed.add(wallpaperId + " by " + viewer);
        controller = new WallpaperController(service, Fixtures.idempotent(service), views);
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
        Throwable failure = catchThrowable(() -> list(0, 101, null, null, null));

        assertThat(Fixtures.status(failure)).isEqualTo(400);
        assertThat(Fixtures.code(failure)).isEqualTo("pagination.size-too-large");
    }

    @Test
    void namesEveryParameterThatIsWrong() {
        List<String> tags = List.of("Not A Tag");
        Throwable failure = catchThrowable(() -> controller.list(alice, -1, 0, null, "PLANTS", tags, "no-uuid", 0, 0));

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
        Throwable failure = catchThrowable(() -> list(0, 20, "title,asc", null, null));

        assertThat(Fixtures.code(failure)).isEqualTo("pagination.sort-not-allowed");
    }

    @Test
    void getAnswersWithTheVersionAsETag() {
        ResponseEntity<WallpaperResponse> response = controller.get(alice, Fixtures.id(1));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getETag()).isEqualTo("\"1\"");
        assertThat(response.getBody().id()).isEqualTo(Fixtures.id(1));
    }

    @Test
    void aReadOfAPublishedWallpaperByAnotherUserIsAView() {
        Authentication bob = new UsernamePasswordAuthenticationToken(Fixtures.BOB, null, List.of());

        controller.get(bob, Fixtures.id(1));

        assertThat(viewed).containsExactly(Fixtures.id(1) + " by " + Fixtures.BOB);
    }

    @Test
    void theViewsOfTheAuthorAndOfWallpapersThatAreNotPublishedAreNotCounted() {
        Authentication moderator = new UsernamePasswordAuthenticationToken(
                "00000000-0000-4000-8000-000000000009", null, List.of(new SimpleGrantedAuthority("ROLE_MODERATOR")));

        controller.get(alice, Fixtures.id(1));
        controller.get(moderator, Fixtures.id(2));
        Throwable hidden = catchThrowable(() -> controller.get(alice, Fixtures.id(2)));

        assertThat(Fixtures.status(hidden)).isEqualTo(404);
        assertThat(viewed).isEmpty();
    }

    @Test
    void aModeratorSeesAWallpaperThatIsNotPublished() {
        Authentication moderator = new UsernamePasswordAuthenticationToken(
                "00000000-0000-4000-8000-000000000009", null, List.of(new SimpleGrantedAuthority("ROLE_MODERATOR")));

        WallpaperResponse seen = controller.get(moderator, Fixtures.id(2)).getBody();
        Throwable failure = catchThrowable(() -> controller.get(alice, Fixtures.id(2)));

        assertThat(seen.status()).isEqualTo("PENDING_MEDIA");
        assertThat(Fixtures.status(failure)).isEqualTo(404);
    }

    @Test
    void aSubjectThatIsNotAUuidIsForbidden() {
        Authentication odd = new UsernamePasswordAuthenticationToken("service-account", null, List.of());

        Throwable failure = catchThrowable(() -> controller.get(odd, Fixtures.id(1)));

        assertThat(Fixtures.status(failure)).isEqualTo(403);
    }

    @Test
    void createAnswers201WithTheLocationAndTheVersionAsETag() {
        CreateWallpaperRequest request =
                new CreateWallpaperRequest(Fixtures.asset(50), "Title", null, List.of("forest"), "NATURE");

        ResponseEntity<WallpaperResponse> response = controller.create(alice, request, null);

        String id = response.getBody().id();
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(response.getHeaders().getLocation()).hasToString("/api/v1/wallpapers/" + id);
        assertThat(response.getHeaders().getETag()).isEqualTo("\"1\"");
        assertThat(store.wallpapers).containsKey(id);
    }

    @Test
    void aKeyThatIsNotAKeyIsAValidationError() {
        CreateWallpaperRequest request =
                new CreateWallpaperRequest(Fixtures.asset(50), "Title", null, List.of(), "NATURE");

        Throwable failure = catchThrowable(() -> controller.create(alice, request, "not a key"));

        assertThat(failure).isInstanceOf(ValidationFailedException.class);
        assertThat(fields(failure)).containsExactly("Idempotency-Key");
        assertThat(store.wallpapers).hasSize(2);
    }

    @Test
    void theSameKeyTwiceThroughTheControllerCreatesOneWallpaper() {
        CreateWallpaperRequest request =
                new CreateWallpaperRequest(Fixtures.asset(50), "Title", null, List.of(), "NATURE");

        ResponseEntity<WallpaperResponse> first = controller.create(alice, request, "key-1");
        ResponseEntity<WallpaperResponse> second = controller.create(alice, request, "key-1");

        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(second.getHeaders().getLocation())
                .isEqualTo(first.getHeaders().getLocation());
    }
}
