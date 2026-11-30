package dev.wallpaperhub.media.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;

/** What the controller refuses before it asks the service for anything (so the service is not needed here). */
class MediaControllerTest {

    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String ID = "ast_01KWP0WGR0BVNKE6VGBVQBM5GG";

    private final UploadService uploads = mock(UploadService.class);
    private final MediaController controller = new MediaController(null, uploads);
    private final Authentication alice = new TestingAuthenticationToken(ALICE.toString(), null);

    private static List<String> fields(ValidationFailedException e) {
        return e.issues().stream().map(ValidationFailedException.Issue::field).toList();
    }

    @Test
    void anUploadWithoutFileAndWithAnUnknownPurposeNamesBothFields() {
        assertThatThrownBy(() -> controller.upload(alice, null, "BOGUS", null))
                .isInstanceOfSatisfying(
                        ValidationFailedException.class,
                        e -> assertThat(fields(e)).containsExactly("file", "purpose"));
    }

    @Test
    void anUploadWithoutPurposeIsRefused() {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[] {1});

        assertThatThrownBy(() -> controller.upload(alice, file, null, null))
                .isInstanceOfSatisfying(
                        ValidationFailedException.class,
                        e -> assertThat(fields(e)).containsExactly("purpose"));
    }

    @Test
    void aValidUploadIsAcceptedWithALocation() {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[] {1});
        when(uploads.upload(eq(ALICE), eq(Purpose.AVATAR), any(), eq("key-1")))
                .thenReturn(new UploadAccepted(ID, "PROCESSING"));

        var response = controller.upload(alice, file, "AVATAR", "key-1");

        assertThat(response.getStatusCode().value()).isEqualTo(202);
        assertThat(response.getHeaders().getLocation()).hasToString("/api/v1/media/" + ID);
        assertThat(response.getBody()).isEqualTo(new UploadAccepted(ID, "PROCESSING"));
    }

    @Test
    void aSubjectThatIsNotAUuidCannotUpload() {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[] {1});

        TestingAuthenticationToken stranger = new TestingAuthenticationToken("not-a-uuid", null);

        assertThatThrownBy(() -> controller.upload(stranger, file, "AVATAR", null))
                .isInstanceOfSatisfying(
                        AppException.class, e -> assertThat(e.status()).isEqualTo(403));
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

    @Test
    void anIdempotencyKeyOfTheWrongFormatIsRefused() {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[] {1});

        for (String key : new String[] {"", "has space", "ümlaut", "x".repeat(65)}) {
            assertThatThrownBy(() -> controller.upload(alice, file, "AVATAR", key))
                    .isInstanceOfSatisfying(
                            ValidationFailedException.class,
                            e -> assertThat(fields(e)).containsExactly("Idempotency-Key"));
        }
    }

    @Test
    void theValidityOfAPresignedUrlIsBetweenAMinuteAndAnHour() {
        assertThatThrownBy(() -> controller.url(alice, ID, "ORIGINAL", 59))
                .isInstanceOfSatisfying(
                        ValidationFailedException.class,
                        e -> assertThat(fields(e)).containsExactly("expiresIn"));
        assertThatThrownBy(() -> controller.url(alice, ID, "ORIGINAL", 3601))
                .isInstanceOfSatisfying(
                        ValidationFailedException.class,
                        e -> assertThat(fields(e)).containsExactly("expiresIn"));
        assertThatThrownBy(() -> controller.url(alice, ID, "", 300))
                .isInstanceOfSatisfying(
                        ValidationFailedException.class,
                        e -> assertThat(fields(e)).containsExactly("variant"));
    }
}
