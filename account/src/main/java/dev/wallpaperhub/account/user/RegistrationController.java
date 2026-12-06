package dev.wallpaperhub.account.user;

import dev.wallpaperhub.platform.idempotency.IdempotencyKey;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /registrations} of contracts/openapi/account.yaml: public (README 4.1 step 1). With an {@code Idempotency-Key} a repeated
 * request gets the first answer back ({@link IdempotentRegistrations}); without one it answers {@code 409 user.username-taken}.
 */
@RestController
@RequestMapping("/api/v1/registrations")
class RegistrationController {

    private final IdempotentRegistrations registrations;

    RegistrationController(IdempotentRegistrations registrations) {
        this.registrations = registrations;
    }

    @PostMapping
    ResponseEntity<UserResponse> register(
            @Valid @RequestBody RegistrationRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        if (idempotencyKey != null && !IdempotencyKey.isValid(idempotencyKey)) {
            throw new ValidationFailedException(
                    List.of(new ValidationFailedException.Issue("Idempotency-Key", "Pattern")));
        }
        return registrations.register(request, idempotencyKey);
    }
}
