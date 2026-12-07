package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.wallpaperhub.platform.problem.AppException;
import org.junit.jupiter.api.Test;

class WallpaperSortTest {

    @Test
    void newestFirstIsTheDefault() {
        assertThat(WallpaperSort.parse(null)).isEqualTo(WallpaperSort.NEWEST);
        assertThat(WallpaperSort.parse(" ")).isEqualTo(WallpaperSort.NEWEST);
    }

    @Test
    void knowsTheValuesOfTheContract() {
        assertThat(WallpaperSort.parse("createdAt,desc")).isEqualTo(WallpaperSort.NEWEST);
        assertThat(WallpaperSort.parse("createdAt,asc")).isEqualTo(WallpaperSort.OLDEST);
        assertThat(WallpaperSort.parse("favoriteCount,desc")).isEqualTo(WallpaperSort.MOST_FAVORITED);
    }

    @Test
    void refusesAnythingElseNamingTheField() {
        assertThatThrownBy(() -> WallpaperSort.parse("title,asc"))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(400);
                    assertThat(e.code()).isEqualTo("pagination.sort-not-allowed");
                    assertThat(e.args()).containsEntry("field", "title");
                });
    }
}
