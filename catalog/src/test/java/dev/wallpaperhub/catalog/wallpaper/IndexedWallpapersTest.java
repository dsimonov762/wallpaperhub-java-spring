package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.junit.jupiter.api.Test;

/** The document of the index for a wallpaper, field by field, against what the seed puts in the index. */
class IndexedWallpapersTest {

    private static Document wallpaper() {
        List<String> tags = List.of("forest", "fog");
        Document wallpaper = Fixtures.published(1, "2026-11-01T10:00:00Z", "NATURE", tags, Fixtures.ALICE, 3840);
        wallpaper.put("title", "Misty Pines");
        wallpaper.put("description", "Fog between the trees");
        wallpaper.put("favoriteCount", 7);
        return wallpaper;
    }

    @Test
    void theDocumentHasTheFieldsOfTheMappingAndNothingElse() {
        Map<String, Object> indexed = IndexedWallpapers.document(wallpaper());

        assertThat(indexed.keySet())
                .containsExactlyInAnyOrder(
                        "title",
                        "description",
                        "tags",
                        "category",
                        "status",
                        "authorId",
                        "dimensions",
                        "favoriteCount",
                        "createdAt",
                        "updatedAt");
        assertThat(indexed).containsEntry("title", "Misty Pines");
        assertThat(indexed).containsEntry("description", "Fog between the trees");
        assertThat(indexed).containsEntry("tags", List.of("forest", "fog"));
        assertThat(indexed).containsEntry("category", "NATURE");
        assertThat(indexed).containsEntry("status", "PUBLISHED");
        assertThat(indexed).containsEntry("authorId", Fixtures.ALICE);
        assertThat(indexed).containsEntry("favoriteCount", 7);
        assertThat(indexed).containsEntry("createdAt", "2026-11-01T10:00:00Z");
    }

    @Test
    void theSizeIsTheOneOfTheWallpaper() {
        Map<String, Object> indexed = IndexedWallpapers.document(wallpaper());

        assertThat(indexed.get("dimensions")).isEqualTo(Map.of("width", 3840, "height", 2160));
    }

    @Test
    void aWallpaperWithoutADescriptionHasNoDescriptionField() {
        Document without = wallpaper();
        without.remove("description");

        assertThat(IndexedWallpapers.document(without)).doesNotContainKey("description");
    }

    @Test
    void aNegativeCountIsZero() {
        Document negative = wallpaper();
        negative.put("favoriteCount", -1);

        assertThat(IndexedWallpapers.document(negative)).containsEntry("favoriteCount", 0);
    }

    @Test
    void onlyAPublishedWallpaperIsIndexed() {
        Document wallpaper = wallpaper();
        assertThat(IndexedWallpapers.indexed(wallpaper)).isTrue();

        wallpaper.put("status", "REMOVED");

        assertThat(IndexedWallpapers.indexed(wallpaper)).isFalse();
    }
}
