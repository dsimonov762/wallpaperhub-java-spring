package dev.wallpaperhub.catalog.media;

/** What catalog-service asks media-service. */
public interface MediaClient {

    /**
     * {@code GET /api/v1/media/{assetId}} with the token of this service (role {@code internal}), so that media does not apply its
     * owner check: catalog compares the owner itself.
     *
     * @throws dev.wallpaperhub.platform.problem.AppException {@code 404 media.asset-not-found}, or {@code 503 upstream.unavailable}
     *     when media cannot be reached or answers with an error
     */
    MediaAsset asset(String assetId);
}
