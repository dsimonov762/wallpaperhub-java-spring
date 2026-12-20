package dev.wallpaperhub.notification.security;

import dev.wallpaperhub.platform.problem.AppException;
import java.util.UUID;
import org.springframework.security.core.Authentication;

/** Who is calling, from the validated token. */
public final class Caller {

    private Caller() {}

    /** The {@code sub} of the token is the user id; a subject that is not a UUID has no inbox and no preferences. */
    public static String id(Authentication authentication) {
        try {
            return UUID.fromString(authentication.getName()).toString();
        } catch (IllegalArgumentException e) {
            throw AppException.forbidden(null);
        }
    }

    public static boolean isAdmin(Authentication authentication) {
        return authentication.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }
}
