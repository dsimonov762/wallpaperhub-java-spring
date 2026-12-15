package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.catalog.account.Author;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The wallpapers of an author follow account: a new snapshot is copied to all of them, a deleted author takes them out of the reads. */
class WallpaperAuthorEventsTest {

    private FakeWallpaperStore store;
    private WallpaperService service;

    @BeforeEach
    void setUp() {
        store = new FakeWallpaperStore();
        service = Fixtures.service(store);
        List<String> tags = List.of("forest");
        store.insert(Fixtures.published(1, "2026-11-01T10:00:00Z", "NATURE", tags, Fixtures.ALICE, 3840));
        store.insert(Fixtures.pending(4, Fixtures.ALICE));
        store.insert(Fixtures.published(2, "2026-11-02T10:00:00Z", "SPACE", tags, Fixtures.BOB, 2560));
    }

    private Document author(int n) {
        return store.wallpapers.get(Fixtures.id(n)).get("author", Document.class);
    }

    @Test
    void aNewSnapshotIsCopiedToAllTheWallpapersOfTheAuthor() {
        long changed = service.authorChanged(new Author(Fixtures.ALICE, "alice_w", "Alice W", null));

        assertThat(changed).isEqualTo(2);
        assertThat(author(1).getString("displayName")).isEqualTo("Alice W");
        assertThat(author(4).getString("username")).isEqualTo("alice_w");
        assertThat(author(2).getString("username")).isEqualTo("bob");
    }

    @Test
    void aDeletedAuthorHasNoWallpaperLeftInTheReads() {
        long changed = service.authorDeleted(Fixtures.ALICE);

        assertThat(changed).isEqualTo(2);
        assertThat(store.wallpapers.get(Fixtures.id(1)).getString("status")).isEqualTo("REMOVED");
        assertThat(store.wallpapers.get(Fixtures.id(4)).getString("status")).isEqualTo("REMOVED");
        assertThat(store.wallpapers.get(Fixtures.id(2)).getString("status")).isEqualTo("PUBLISHED");
        assertThat(service.authorDeleted(Fixtures.ALICE)).isZero();
    }
}
