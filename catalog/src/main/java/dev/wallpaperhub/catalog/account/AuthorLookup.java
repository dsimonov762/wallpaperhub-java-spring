package dev.wallpaperhub.catalog.account;

import dev.wallpaperhub.platform.problem.AppException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/** What catalog-service asks account-service. */
public interface AuthorLookup {

    /**
     * {@code AccountService.GetUser} of contracts/proto.
     *
     * @throws dev.wallpaperhub.platform.problem.AppException {@code 404 user.not-found} (unknown or deleted user), or
     *     {@code 503 upstream.unavailable} when account cannot be reached in time, after the retries, or answers with an error
     */
    Author find(String userId);

    /**
     * {@code AccountService.GetUsersByIds}: the authors of these users in as few calls as the limit of the call allows. A user that is
     * unknown or deleted is not in the map (that is not an error here). The default asks one by one, so that an implementation that has
     * no batch call still works.
     *
     * @throws dev.wallpaperhub.platform.problem.AppException {@code 503 upstream.unavailable} as for {@link #find}
     */
    default Map<String, Author> findAll(Collection<String> userIds) {
        Map<String, Author> found = new LinkedHashMap<>();
        for (String id : userIds) {
            try {
                found.put(id, find(id));
            } catch (AppException e) {
                if (e.status() != 404) {
                    throw e;
                }
            }
        }
        return found;
    }
}
