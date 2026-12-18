package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.catalog.account.Author;
import dev.wallpaperhub.catalog.account.AuthorLookup;
import dev.wallpaperhub.platform.problem.AppException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The loader of {@code Wallpaper.author}: one call to account for a whole page, the snapshot when account cannot help. */
class GraphQlAuthorsTest {

    private AuthorLookup lookup;
    private GraphQlAuthors authors;

    @BeforeEach
    void setUp() {
        lookup = mock(AuthorLookup.class);
        authors = new GraphQlAuthors(lookup);
    }

    /** Wallpapers 1 to {@code count}: those with an odd number are Alice's, the others Bob's (snapshots "Author"). */
    private static List<WallpaperResponse> wallpapers(int count) {
        List<WallpaperResponse> list = new ArrayList<>();
        for (int n = 1; n <= count; n++) {
            String author = n % 2 == 1 ? Fixtures.ALICE : Fixtures.BOB;
            list.add(WallpaperMapper.response(
                    Fixtures.published(n, "2026-11-01T10:00:00Z", "NATURE", List.of(), author, 3840), false));
        }
        return list;
    }

    @Test
    void twentyWallpapersOfTwoAuthorsAreOneCallForTwoUsers() {
        List<WallpaperResponse> page = wallpapers(20);
        Author alice = new Author(Fixtures.ALICE, "alice", "Alice A.", null);
        Author bob = new Author(Fixtures.BOB, "bob", "Bob B.", "http://localhost:9000/avatars/b.webp");
        when(lookup.findAll(anyCollection())).thenReturn(Map.of(alice.id(), alice, bob.id(), bob));

        Map<WallpaperResponse, AuthorResponse> loaded = authors.load(page);

        verify(lookup, times(1)).findAll(Set.of(Fixtures.ALICE, Fixtures.BOB));
        verifyNoMoreInteractions(lookup);
        assertThat(loaded).hasSize(20);
        assertThat(loaded.get(page.get(0)).displayName()).isEqualTo("Alice A.");
        assertThat(loaded.get(page.get(1)).displayName()).isEqualTo("Bob B.");
        assertThat(loaded.get(page.get(1)).avatarUrl()).isEqualTo("http://localhost:9000/avatars/b.webp");
    }

    @Test
    void aUserThatAccountDoesNotKnowKeepsTheSnapshot() {
        List<WallpaperResponse> page = wallpapers(2);
        Author alice = new Author(Fixtures.ALICE, "alice", "Alice A.", null);
        when(lookup.findAll(anyCollection())).thenReturn(Map.of(alice.id(), alice));

        Map<WallpaperResponse, AuthorResponse> loaded = authors.load(page);

        assertThat(loaded.get(page.get(0)).displayName()).isEqualTo("Alice A.");
        assertThat(loaded.get(page.get(1))).isEqualTo(page.get(1).author());
    }

    @Test
    void whenAccountIsDownEveryAuthorIsTheSnapshot() {
        List<WallpaperResponse> page = wallpapers(3);
        when(lookup.findAll(anyCollection())).thenThrow(AppException.dependencyDown("account"));

        Map<WallpaperResponse, AuthorResponse> loaded = authors.load(page);

        for (WallpaperResponse wallpaper : page) {
            assertThat(loaded.get(wallpaper)).isEqualTo(wallpaper.author());
        }
    }
}
