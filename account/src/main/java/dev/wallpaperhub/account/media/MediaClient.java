package dev.wallpaperhub.account.media;

/** What account-service asks media-service. */
public interface MediaClient {

    /**
     * {@code GET /api/v1/media/{assetId}} with the caller's own {@code Authorization} header, so media applies its owner check.
     *
     * @throws dev.wallpaperhub.platform.problem.AppException {@code 404 media.asset-not-found}, {@code 403 media.asset-not-owned},
     *     or {@code 503 upstream.unavailable} when media cannot be reached or answers with an error
     */
    MediaAsset asset(String assetId, String authorization);
}
