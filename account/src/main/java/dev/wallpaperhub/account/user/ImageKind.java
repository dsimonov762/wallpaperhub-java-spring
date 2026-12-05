package dev.wallpaperhub.account.user;

/** The two images of a profile; {@code purpose} is the media-service purpose that an asset must have to be used for it. */
enum ImageKind {
    AVATAR("AVATAR", "avatarAssetId", "avatarUrl", "AVATAR_CHANGED", "AVATAR_PROCESSED", "AVATAR_REJECTED"),
    BANNER("BANNER", "bannerAssetId", "bannerUrl", "BANNER_CHANGED", "BANNER_PROCESSED", "BANNER_REJECTED");

    private final String purpose;
    private final String assetField;
    private final String urlField;
    private final String auditAction;
    private final String processedAction;
    private final String rejectedAction;

    ImageKind(
            String purpose,
            String assetField,
            String urlField,
            String auditAction,
            String processedAction,
            String rejectedAction) {
        this.purpose = purpose;
        this.assetField = assetField;
        this.urlField = urlField;
        this.auditAction = auditAction;
        this.processedAction = processedAction;
        this.rejectedAction = rejectedAction;
    }

    String purpose() {
        return purpose;
    }

    /** The name of the field in the {@code before}/{@code after} of the audit row (the API's name for it). */
    String assetField() {
        return assetField;
    }

    /** The same for the URL of the image. */
    String urlField() {
        return urlField;
    }

    String auditAction() {
        return auditAction;
    }

    /** The audit action when media-service reports the image as ready (the actor is the system). */
    String processedAction() {
        return processedAction;
    }

    /** The audit action when media-service reports that it refused the image (the actor is the system). */
    String rejectedAction() {
        return rejectedAction;
    }

    /** The kind of a media-service {@code purpose}, or null for any other purpose (a wallpaper is not account's business). */
    static ImageKind ofPurpose(String purpose) {
        for (ImageKind kind : values()) {
            if (kind.purpose.equals(purpose)) {
                return kind;
            }
        }
        return null;
    }
}
