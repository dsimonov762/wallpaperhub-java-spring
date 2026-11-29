package dev.wallpaperhub.account.user;

/** The two images of a profile; {@code purpose} is the media-service purpose that an asset must have to be used for it. */
enum ImageKind {
    AVATAR("AVATAR", "avatarAssetId", "AVATAR_CHANGED"),
    BANNER("BANNER", "bannerAssetId", "BANNER_CHANGED");

    private final String purpose;
    private final String assetField;
    private final String auditAction;

    ImageKind(String purpose, String assetField, String auditAction) {
        this.purpose = purpose;
        this.assetField = assetField;
        this.auditAction = auditAction;
    }

    String purpose() {
        return purpose;
    }

    /** The name of the field in the {@code before}/{@code after} of the audit row (the API's name for it). */
    String assetField() {
        return assetField;
    }

    String auditAction() {
        return auditAction;
    }
}
