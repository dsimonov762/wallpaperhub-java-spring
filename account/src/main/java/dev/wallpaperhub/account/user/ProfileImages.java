package dev.wallpaperhub.account.user;

import dev.wallpaperhub.account.media.MediaAsset;
import dev.wallpaperhub.account.media.MediaClient;
import dev.wallpaperhub.platform.problem.AppException;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Avatar and banner (README 4.2): the asset is verified with media-service first, with the caller's own token, and only then is
 * anything written. Not transactional on purpose: no database connection is held while media is asked (it may take its
 * 2 s timeout), the change itself is one short transaction in {@link UserService#applyImage}.
 *
 * <p>media-service applies the owner check (it answers {@code 403} for an asset of somebody else, and account passes that on as
 * {@code media.asset-not-owned}); account checks what media does not decide for it: the purpose and the status.
 * {@code PROCESSING} is accepted: the link is made and the URL stays empty until media has made the variants.
 */
@Service
class ProfileImages {

    private final MediaClient media;
    private final UserService users;

    ProfileImages(MediaClient media, UserService users) {
        this.media = media;
        this.users = users;
    }

    UserEntity set(UUID userId, ImageKind kind, String assetId, Long expectedVersion, String authorization) {
        users.get(userId); // user.not-found before media is asked about anything
        MediaAsset asset = media.asset(assetId, authorization);
        if (asset.rejected()) {
            throw AppException.conflict("media.asset-rejected");
        }
        if (!kind.purpose().equals(asset.purpose())) {
            throw AppException.conflict("media.asset-purpose-mismatch");
        }
        return users.applyImage(userId, kind, assetId, asset.largestVariantUrl(), expectedVersion);
    }
}
