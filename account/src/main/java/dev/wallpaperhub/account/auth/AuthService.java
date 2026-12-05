package dev.wallpaperhub.account.auth;

import dev.wallpaperhub.account.keycloak.KeycloakTokens;
import dev.wallpaperhub.account.keycloak.RefreshTokenRefusedException;
import dev.wallpaperhub.account.keycloak.TokenSet;
import dev.wallpaperhub.platform.problem.AppException;
import java.time.Clock;
import java.util.Base64;
import java.util.Map;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * The educational token endpoints (README 7): the shape of the refresh token is checked here ({@code typ=Refresh}, {@code azp},
 * {@code exp}; the signature is Keycloak's to check), then Keycloak does the exchange or the revocation for the client the token
 * was issued to. Whatever is wrong with a token is {@code 401 auth.refresh-token-invalid}; the token itself is never logged.
 */
@Service
class AuthService {

    private final KeycloakTokens tokens;
    private final JsonMapper mapper;
    private final Clock clock;

    AuthService(KeycloakTokens tokens, JsonMapper mapper, Clock clock) {
        this.tokens = tokens;
        this.mapper = mapper;
        this.clock = clock;
    }

    TokenSet refresh(String refreshToken) {
        String client = clientOf(refreshToken);
        try {
            return tokens.refresh(client, refreshToken);
        } catch (RefreshTokenRefusedException e) {
            throw invalid();
        }
    }

    void logout(String refreshToken) {
        String client = clientOf(refreshToken);
        try {
            tokens.logout(client, refreshToken);
        } catch (RefreshTokenRefusedException e) {
            throw invalid();
        }
    }

    /** The {@code azp} of a token that is a refresh token and has not expired; otherwise {@code 401}. */
    private String clientOf(String token) {
        int first = token.indexOf('.');
        int second = first < 0 ? -1 : token.indexOf('.', first + 1);
        if (first < 1 || second < first + 2 || token.indexOf('.', second + 1) >= 0) {
            throw invalid();
        }
        try {
            byte[] payload = Base64.getUrlDecoder().decode(token.substring(first + 1, second));
            Map<?, ?> claims = mapper.readValue(payload, Map.class);
            Object azp = claims.get("azp");
            boolean refresh = "Refresh".equals(claims.get("typ"));
            long now = clock.instant().getEpochSecond();
            boolean live = claims.get("exp") instanceof Number exp && exp.longValue() > now;
            if (refresh && live && azp instanceof String client && !client.isBlank()) {
                return client;
            }
        } catch (RuntimeException e) {
            throw invalid();
        }
        throw invalid();
    }

    private static AppException invalid() {
        return new AppException(401, "unauthorized", "auth.refresh-token-invalid", Map.of());
    }
}
