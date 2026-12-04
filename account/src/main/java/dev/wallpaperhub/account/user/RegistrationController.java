package dev.wallpaperhub.account.user;

import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /registrations} of contracts/openapi/account.yaml: public (README 4.1 step 1). The {@code Idempotency-Key} header of
 * the contract is not used yet: a repeated request answers {@code 409 user.username-taken}.
 */
@RestController
@RequestMapping("/api/v1/registrations")
class RegistrationController {

    private final RegistrationService service;

    RegistrationController(RegistrationService service) {
        this.service = service;
    }

    @PostMapping
    ResponseEntity<UserResponse> register(@Valid @RequestBody RegistrationRequest request) {
        UserEntity user = service.register(request);
        return ResponseEntity.created(URI.create("/api/v1/users/" + user.getId()))
                .eTag(Long.toString(user.getVersion()))
                .body(UserResponse.of(user));
    }
}
