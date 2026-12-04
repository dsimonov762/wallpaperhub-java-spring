package dev.wallpaperhub.account.keycloak;

/** What account-service gives Keycloak when a user registers. The password is plain text on its way to Keycloak and nowhere else. */
public record NewKeycloakUser(String username, String email, String password, String displayName, String locale) {

    /** Never the password. */
    @Override
    public String toString() {
        return "NewKeycloakUser[username=" + username + "]";
    }
}
