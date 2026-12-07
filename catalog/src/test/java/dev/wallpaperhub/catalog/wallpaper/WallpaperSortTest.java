package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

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
        Throwable failure = catchThrowable(() -> WallpaperSort.parse("title,asc"));

        assertThat(Fixtures.status(failure)).isEqualTo(400);
        assertThat(Fixtures.code(failure)).isEqualTo("pagination.sort-not-allowed");
        assertThat(((AppException) failure).args()).containsEntry("field", "title");
    }
}
