package dev.wallpaperhub.account.user;

import java.time.Instant;
import java.util.UUID;

/**
 * {@code User} of account.yaml: the caller's own profile, with the e-mail address. {@code avatarUrl} and {@code bannerUrl} are the
 * public URLs of the largest variants, stored when the asset was linked; {@code null} without an image, and while media-service
 * is still processing the asset.
 */
public record UserResponse(
        UUID id,
        String username,
        String email,
        String displayName,
        String bio,
        String locale,
        String avatarAssetId,
        String avatarUrl,
        String bannerAssetId,
        String bannerUrl,
        String status,
        Instant createdAt,
        Instant updatedAt) {

    static UserResponse of(UserEntity user) {
        return new UserResponse(
                user.getId(),
                user.getUsername(),
                user.getEmail(),
                user.getDisplayName(),
                user.getBio(),
                user.getLocale(),
                user.getAvatarAssetId(),
                user.getAvatarUrl(),
                user.getBannerAssetId(),
                user.getBannerUrl(),
                user.getStatus(),
                user.getCreatedAt(),
                user.getUpdatedAt());
    }
}
