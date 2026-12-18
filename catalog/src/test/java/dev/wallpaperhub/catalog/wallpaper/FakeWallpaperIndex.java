package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.search.SearchUnavailableException;
import dev.wallpaperhub.catalog.search.WallpaperIndex;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** The index of a test: remembers every request; can be {@link #down}, and can refuse the ids in {@link #refuse} once. */
final class FakeWallpaperIndex implements WallpaperIndex {

    final List<List<Change>> requests = new ArrayList<>();
    final List<String> authors = new ArrayList<>();
    final Set<String> refuse = new HashSet<>();
    /** What the index holds, by id, as {@link #fetch} and {@link #forEachId} answer. */
    final Map<String, Map<String, Object>> content = new LinkedHashMap<>();

    boolean down;

    @Override
    public Set<String> apply(List<Change> changes) {
        if (down) {
            throw new SearchUnavailableException("down in the test");
        }
        requests.add(List.copyOf(changes));
        Set<String> again = new HashSet<>();
        for (Change change : changes) {
            if (refuse.remove(change.id())) {
                again.add(change.id());
            }
        }
        return again;
    }

    @Override
    public Map<String, Map<String, Object>> fetch(Collection<String> ids) {
        if (down) {
            throw new SearchUnavailableException("down in the test");
        }
        Map<String, Map<String, Object>> found = new LinkedHashMap<>();
        for (String id : ids) {
            if (content.containsKey(id)) {
                found.put(id, content.get(id));
            }
        }
        return found;
    }

    @Override
    public void forEachId(int batch, Consumer<List<String>> sink) {
        if (down) {
            throw new SearchUnavailableException("down in the test");
        }
        List<String> ids = List.copyOf(content.keySet());
        for (int from = 0; from < ids.size(); from += batch) {
            sink.accept(ids.subList(from, Math.min(from + batch, ids.size())));
        }
    }

    @Override
    public long deleteByAuthor(String authorId) {
        if (down) {
            throw new SearchUnavailableException("down in the test");
        }
        authors.add(authorId);
        return 1;
    }
}
