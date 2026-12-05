package dev.wallpaperhub.account.keycloak;

/** TokenResponse of account.yaml: what Keycloak answers to a refresh, in the names of the API. */
public record TokenSet(
        String accessToken, String refreshToken, String tokenType, long expiresIn, long refreshExpiresIn) {

    /** Never the tokens: they are credentials. */
    @Override
    public String toString() {
        return "TokenSet[expiresIn=" + expiresIn + "]";
    }
}
