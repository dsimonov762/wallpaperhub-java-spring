package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.account.Author;
import dev.wallpaperhub.catalog.account.AuthorLookup;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * {@code Wallpaper.author}, the loader of the contract: all the wallpapers of one request ask for their authors together, and
 * account answers with one {@code GetUsersByIds} call. A user that account no longer knows, and every user when account does not
 * answer, keep the author snapshot that is stored with the wallpaper.
 */
@Component
class GraphQlAuthors {

    private static final Logger LOG = LoggerFactory.getLogger(GraphQlAuthors.class);

    private final AuthorLookup authors;

    GraphQlAuthors(AuthorLookup authors) {
        this.authors = authors;
    }

    Map<WallpaperResponse, AuthorResponse> load(List<WallpaperResponse> wallpapers) {
        Set<String> ids = new LinkedHashSet<>();
        for (WallpaperResponse wallpaper : wallpapers) {
            ids.add(wallpaper.author().id());
        }
        Map<String, Author> current = Map.of();
        try {
            current = authors.findAll(ids);
        } catch (RuntimeException e) {
            // the snapshot is good enough for a read; the failure is the breaker's and the log's business, not the
            // caller's
            LOG.warn(
                    "the authors come from the snapshots of the wallpapers: {}",
                    e.getClass().getSimpleName());
        }
        Map<WallpaperResponse, AuthorResponse> result = new LinkedHashMap<>();
        for (WallpaperResponse wallpaper : wallpapers) {
            Author fresh = current.get(wallpaper.author().id());
            result.put(wallpaper, fresh == null ? wallpaper.author() : response(fresh));
        }
        return result;
    }

    private static AuthorResponse response(Author author) {
        return new AuthorResponse(author.id(), author.username(), author.displayName(), author.avatarUrl());
    }
}
