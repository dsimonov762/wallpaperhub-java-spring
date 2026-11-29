package dev.wallpaperhub.media.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/** What the controller refuses before it asks the service for anything (so the service is not needed here). */
class MediaControllerTest {

    private final MediaController controller = new MediaController(null);

    private static List<String> fields(ValidationFailedException e) {
        return e.issues().stream().map(ValidationFailedException.Issue::field).toList();
    }

    @Test
    void anUploadWithoutFileAndWithAnUnknownPurposeNamesBothFields() {
        assertThatThrownBy(() -> controller.upload(null, "BOGUS"))
                .isInstanceOfSatisfying(
                        ValidationFailedException.class,
                        e -> assertThat(fields(e)).containsExactly("file", "purpose"));
    }

    @Test
    void anUploadWithoutPurposeIsRefused() {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[] {1});

        assertThatThrownBy(() -> controller.upload(file, null))
                .isInstanceOfSatisfying(
                        ValidationFailedException.class,
                        e -> assertThat(fields(e)).containsExactly("purpose"));
    }

    @Test
    void aValidUploadIsStillAStandIn() {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[] {1});

        assertThatThrownBy(() -> controller.upload(file, "AVATAR"))
                .isInstanceOfSatisfying(
                        AppException.class, e -> assertThat(e.status()).isEqualTo(501));
    }

    @Test
    void aPageSizeAbove100IsTooLarge() {
        assertThatThrownBy(() -> controller.list(null, 0, 101, null, null, null))
                .isInstanceOfSatisfying(
                        AppException.class, e -> assertThat(e.code()).isEqualTo("pagination.size-too-large"));
    }

    @Test
    void aFilterThatIsNotAValueOfTheContractIsRefused() {
        assertThatThrownBy(() -> controller.list(null, 0, 20, null, "AVATARS", "DONE"))
                .isInstanceOfSatisfying(
                        ValidationFailedException.class,
                        e -> assertThat(fields(e)).containsExactly("purpose", "status"));
    }

    @Test
    void aNegativePageIsRefused() {
        assertThatThrownBy(() -> controller.list(null, -1, 20, null, null, null))
                .isInstanceOfSatisfying(
                        ValidationFailedException.class,
                        e -> assertThat(fields(e)).containsExactly("page"));
    }

    @Test
    void onlyTheSortsOfTheContractAreAllowed() {
        assertThat(MediaService.newestFirst(null)).isTrue();
        assertThat(MediaService.newestFirst("createdAt,desc")).isTrue();
        assertThat(MediaService.newestFirst("createdAt,asc")).isFalse();
        assertThatThrownBy(() -> MediaService.newestFirst("size,desc"))
                .isInstanceOfSatisfying(
                        AppException.class, e -> assertThat(e.code()).isEqualTo("pagination.sort-not-allowed"));
    }
}
