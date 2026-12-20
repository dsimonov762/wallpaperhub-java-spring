package dev.wallpaperhub.notification.account;

/** The users of account-service, as far as notification needs them. */
public interface UserDirectory {

    /**
     * One user.
     *
     * @throws dev.wallpaperhub.platform.problem.AppException {@code 404 user.not-found} for an unknown or deleted user, {@code 503
     *     upstream.unavailable} when account does not answer
     */
    UserInfo find(String userId);
}
