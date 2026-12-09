package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.account.Author;
import dev.wallpaperhub.catalog.account.AuthorLookup;
import dev.wallpaperhub.platform.problem.AppException;

/** Account in memory: every user is called after the id it is asked for, unless a test makes it fail. */
final class FakeAuthorLookup implements AuthorLookup {

    AppException failure;
    int lookups;

    @Override
    public Author find(String userId) {
        lookups++;
        if (failure != null) {
            throw failure;
        }
        return new Author(userId, "alice", "Alice A.", null);
    }
}
