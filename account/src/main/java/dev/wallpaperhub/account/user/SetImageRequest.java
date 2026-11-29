package dev.wallpaperhub.account.user;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** The body of {@code PUT /users/me/avatar} and {@code /banner} (SetImageRequest of account.yaml). */
public class SetImageRequest {

    @NotNull
    @Pattern(regexp = "^ast_[0-9A-HJKMNP-TV-Z]{26}$")
    private String assetId;

    public String getAssetId() {
        return assetId;
    }

    public void setAssetId(String assetId) {
        this.assetId = assetId;
    }
}
