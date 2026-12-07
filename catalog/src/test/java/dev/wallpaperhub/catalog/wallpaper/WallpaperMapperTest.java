package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.Test;

class WallpaperMapperTest {

    @Test
    void mapsAPublishedWallpaper() {
        Document document =
                Fixtures.published(1, "2026-11-09T12:00:00Z", "NATURE", List.of("forest", "fog"), Fixtures.ALICE, 3840);

        WallpaperView view = WallpaperMapper.view(document, true);

        WallpaperResponse wallpaper = view.wallpaper();
        assertThat(view.version()).isEqualTo(1);
        assertThat(wallpaper.id()).isEqualTo(Fixtures.id(1));
        assertThat(wallpaper.title()).isEqualTo("Wallpaper 1");
        assertThat(wallpaper.tags()).containsExactly("forest", "fog");
        assertThat(wallpaper.status()).isEqualTo("PUBLISHED");
        assertThat(wallpaper.variants()).hasSize(2);
        assertThat(wallpaper.variants().get(0).kind()).isEqualTo("THUMBNAIL");
        assertThat(wallpaper.dimensions()).isEqualTo(new DimensionsResponse(3840, 2160));
        assertThat(wallpaper.palette()).containsExactly("#2b3a2f", "#8aa08c");
        assertThat(wallpaper.author().username()).isEqualTo("alice");
        assertThat(wallpaper.author().avatarUrl()).isNull();
        assertThat(wallpaper.favoritedByMe()).isTrue();
        assertThat(wallpaper.createdAt()).isEqualTo(Instant.parse("2026-11-09T12:00:00Z"));
    }

    @Test
    void aWallpaperWhoseMediaIsPendingHasNoVariantsAndNoDimensions() {
        WallpaperResponse wallpaper = WallpaperMapper.response(Fixtures.pending(2, Fixtures.BOB), false);

        assertThat(wallpaper.status()).isEqualTo("PENDING_MEDIA");
        assertThat(wallpaper.variants()).isEmpty();
        assertThat(wallpaper.dimensions()).isNull();
        assertThat(wallpaper.palette()).isEmpty();
        assertThat(wallpaper.blurhash()).isNull();
        assertThat(wallpaper.favoritedByMe()).isFalse();
    }

    @Test
    void aNumberStoredAsALongIsStillANumber() {
        Document document = Fixtures.pending(3, Fixtures.BOB);
        document.put("favoriteCount", 12L);
        document.put("version", 4L);

        WallpaperView view = WallpaperMapper.view(document, false);

        assertThat(view.wallpaper().favoriteCount()).isEqualTo(12);
        assertThat(view.version()).isEqualTo(4);
    }
}
