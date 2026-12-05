package dev.wallpaperhub.account.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.account.keycloak.KeycloakTokens;
import dev.wallpaperhub.account.keycloak.RefreshTokenRefusedException;
import dev.wallpaperhub.account.keycloak.TokenSet;
import dev.wallpaperhub.platform.problem.AppException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The shape check of the refresh token and the translation of what Keycloak answers. */
class AuthServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");
    private static final TokenSet TOKENS = new TokenSet("a1", "r2", "Bearer", 300, 1800);

    private KeycloakTokens keycloak;
    private AuthService service;

    @BeforeEach
    void setUp() {
        keycloak = mock(KeycloakTokens.class);
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        service = new AuthService(keycloak, JsonMapper.builder().build(), clock);
    }

    private static String token(String claims) {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String header = encoder.encodeToString("{\"alg\":\"HS512\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payload = encoder.encodeToString(claims.getBytes(StandardCharsets.UTF_8));
        return header + "." + payload + ".signature";
    }

    private static String refreshToken(String type, String client, long exp) {
        return token("{\"typ\":\"" + type + "\",\"azp\":\"" + client + "\",\"exp\":" + exp + "}");
    }

    private static RuntimeException failure(Runnable call) {
        try {
            call.run();
        } catch (RuntimeException e) {
            return e;
        }
        throw new AssertionError("expected a failure");
    }

    private void assertInvalid(String token) {
        RuntimeException refresh = failure(() -> service.refresh(token));
        RuntimeException logout = failure(() -> service.logout(token));
        assertThat(refresh).isInstanceOf(AppException.class);
        assertThat(logout).isInstanceOf(AppException.class);
        AppException problem = (AppException) refresh;
        assertThat(problem.status()).isEqualTo(401);
        assertThat(problem.code()).isEqualTo("auth.refresh-token-invalid");
        verifyNoInteractions(keycloak);
    }

    @Test
    void aRefreshTokenIsExchangedForTheClientItWasIssuedTo() {
        String token = refreshToken("Refresh", "web-spa", NOW.getEpochSecond() + 60);
        when(keycloak.refresh("web-spa", token)).thenReturn(TOKENS);

        TokenSet result = service.refresh(token);

        assertThat(result).isSameAs(TOKENS);
    }

    @Test
    void aLogoutGoesToKeycloakForTheClientOfTheToken() {
        String token = refreshToken("Refresh", "web-spa", NOW.getEpochSecond() + 60);

        service.logout(token);

        verify(keycloak).logout("web-spa", token);
    }

    @Test
    void somethingThatIsNotAJwtIsInvalid() {
        assertInvalid("garbage");
        assertInvalid("a.b");
        assertInvalid("a.b.c.d");
        assertInvalid("..");
        assertInvalid("header.%%%.signature");
        assertInvalid(token("not json"));
    }

    @Test
    void onlyAnUnexpiredRefreshTokenWithAClientIsAccepted() {
        assertInvalid(refreshToken("Bearer", "web-spa", NOW.getEpochSecond() + 60));
        assertInvalid(refreshToken("Offline", "web-spa", NOW.getEpochSecond() + 60));
        assertInvalid(refreshToken("Refresh", "web-spa", NOW.getEpochSecond() - 1));
        assertInvalid(refreshToken("Refresh", "web-spa", NOW.getEpochSecond()));
        assertInvalid(refreshToken("Refresh", " ", NOW.getEpochSecond() + 60));
        assertInvalid(token("{\"typ\":\"Refresh\",\"exp\":" + (NOW.getEpochSecond() + 60) + "}"));
        assertInvalid(token("{\"typ\":\"Refresh\",\"azp\":\"web-spa\"}"));
    }

    @Test
    void aTokenThatKeycloakRefusesIsInvalidToo() {
        String token = refreshToken("Refresh", "web-spa", NOW.getEpochSecond() + 60);
        doThrow(new RefreshTokenRefusedException()).when(keycloak).refresh(any(), any());
        doThrow(new RefreshTokenRefusedException()).when(keycloak).logout(any(), any());

        RuntimeException refresh = failure(() -> service.refresh(token));
        RuntimeException logout = failure(() -> service.logout(token));

        assertThat(((AppException) refresh).code()).isEqualTo("auth.refresh-token-invalid");
        assertThat(((AppException) logout).code()).isEqualTo("auth.refresh-token-invalid");
    }

    @Test
    void aKeycloakThatIsDownStaysA503() {
        String token = refreshToken("Refresh", "web-spa", NOW.getEpochSecond() + 60);
        doThrow(AppException.dependencyDown("keycloak")).when(keycloak).refresh(any(), any());

        RuntimeException e = failure(() -> service.refresh(token));

        assertThat(((AppException) e).status()).isEqualTo(503);
    }
}
