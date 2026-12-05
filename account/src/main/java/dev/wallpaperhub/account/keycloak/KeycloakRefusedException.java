package dev.wallpaperhub.account.keycloak;

/** Keycloak answered, and refused the user: the name or address is taken, or the password does not satisfy the realm policy. */
public class KeycloakRefusedException extends RuntimeException {

    /** Why Keycloak refused. */
    public enum Reason {
        USERNAME_TAKEN,
        EMAIL_TAKEN,
        PASSWORD,
        INVALID
    }

    private final Reason reason;

    public KeycloakRefusedException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
