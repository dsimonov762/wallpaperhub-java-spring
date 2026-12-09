package dev.wallpaperhub.catalog.account;

/** What catalog-service asks account-service. */
public interface AuthorLookup {

    /**
     * {@code AccountService.GetUser} of contracts/proto.
     *
     * @throws dev.wallpaperhub.platform.problem.AppException {@code 404 user.not-found} (unknown or deleted user), or
     *     {@code 503 upstream.unavailable} when account cannot be reached in time, after the retries, or answers with an error
     */
    Author find(String userId);
}
