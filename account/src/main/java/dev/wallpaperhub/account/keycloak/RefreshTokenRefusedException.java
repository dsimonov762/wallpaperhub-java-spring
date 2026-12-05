package dev.wallpaperhub.account.keycloak;

/** Keycloak answered, and does not accept the refresh token: expired, revoked, from another session or another client. */
public class RefreshTokenRefusedException extends RuntimeException {

    public RefreshTokenRefusedException() {
        super("refresh token refused");
    }
}
