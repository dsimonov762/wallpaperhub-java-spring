package dev.wallpaperhub.notification.preferences;

import dev.wallpaperhub.notification.security.Caller;
import dev.wallpaperhub.platform.web.ETags;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET} and {@code PUT /notification-preferences} of notification.yaml; the ETag is the version. */
@RestController
@RequestMapping("/api/v1/notification-preferences")
class PreferencesController {

    private final PreferencesService service;

    PreferencesController(PreferencesService service) {
        this.service = service;
    }

    @GetMapping
    ResponseEntity<PreferencesBody> get(Authentication authentication) {
        return ok(service.get(Caller.id(authentication)));
    }

    @PutMapping
    ResponseEntity<PreferencesBody> replace(
            Authentication authentication,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody PreferencesBody body) {
        Long expected = ETags.expectedVersion(ifMatch);
        return ok(service.replace(Caller.id(authentication), body, expected));
    }

    private static ResponseEntity<PreferencesBody> ok(Preferences preferences) {
        return ResponseEntity.ok().eTag(Long.toString(preferences.version())).body(PreferencesBody.of(preferences));
    }
}
