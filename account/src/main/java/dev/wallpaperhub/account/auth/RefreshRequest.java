package dev.wallpaperhub.account.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** RefreshRequest of account.yaml. */
public record RefreshRequest(@NotBlank @Size(max = 8192) String refreshToken) {

    /** Never the token: it is a credential. */
    @Override
    public String toString() {
        return "RefreshRequest[]";
    }
}
