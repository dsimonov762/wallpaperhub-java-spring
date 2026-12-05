package dev.wallpaperhub.account.keycloak;

/**
 * The token endpoints of Keycloak that the educational {@code /auth/refresh} and {@code /auth/logout} pass through (README 7).
 * The calls are made for the client the token was issued to ({@code azp}); no credentials of this service are involved, so only
 * tokens of public clients can be used. Both fail with {@code AppException} {@code 503 upstream.unavailable} when Keycloak
 * does not answer.
 */
public interface KeycloakTokens {

    /** New tokens for a refresh token of {@code clientId}. */
    TokenSet refresh(String clientId, String refreshToken);

    /** Ends the session of the refresh token. */
    void logout(String clientId, String refreshToken);
}
