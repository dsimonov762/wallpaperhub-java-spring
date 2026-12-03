package dev.wallpaperhub.media.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import dev.wallpaperhub.media.metrics.MediaMetrics;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.json.JsonMapper;

/** No Docker needed: the row cannot be written, so the original that was stored a moment ago must not stay behind. */
class UploadServiceDatabaseDownTest {

    @Test
    void anOriginalWithoutARowIsRemovedAgain() {
        MediaRepository repository = mock(MediaRepository.class);
        doThrow(new DataAccessResourceFailureException("no connection"))
                .when(repository)
                .insertProcessing(any(), any(), any(), any(), any(), anyLong(), any());
        FakeStorage storage = new FakeStorage();
        UploadService service = new UploadService(
                repository,
                storage,
                Clock.fixed(Instant.parse("2026-11-29T10:00:00Z"), ZoneOffset.UTC),
                new FakeIdempotency(),
                JsonMapper.builder().build(),
                new FakeQueue(),
                new MediaMetrics());
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", ImageSnifferTest.png());

        assertThatThrownBy(() -> service.upload(UUID.randomUUID(), Purpose.WALLPAPER, file, null))
                .isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(storage.originals).isEmpty();
    }
}
