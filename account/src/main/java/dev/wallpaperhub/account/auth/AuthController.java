package dev.wallpaperhub.account.auth;

import dev.wallpaperhub.account.keycloak.TokenSet;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** {@code POST /auth/refresh} and {@code POST /auth/logout} of contracts/openapi/account.yaml: public, educational (README 7). */
@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    private final AuthService service;

    AuthController(AuthService service) {
        this.service = service;
    }

    @PostMapping("/refresh")
    ResponseEntity<TokenSet> refresh(@Valid @RequestBody RefreshRequest request) {
        TokenSet tokens = service.refresh(request.refreshToken());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(tokens);
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@Valid @RequestBody RefreshRequest request) {
        service.logout(request.refreshToken());
        return ResponseEntity.noContent().build();
    }
}
