package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.media.MediaAsset;
import dev.wallpaperhub.catalog.media.MediaClient;
import dev.wallpaperhub.platform.problem.AppException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Media in memory: the assets that a test puts in, and a 404 for all others. */
final class FakeMediaClient implements MediaClient {

    final Map<String, MediaAsset> assets = new HashMap<>();
    /** What an asset looks like from the second look on: it went on while the wallpaper was being created. */
    final Map<String, MediaAsset> later = new HashMap<>();

    int lookups;

    void add(MediaAsset asset) {
        assets.put(asset.id(), asset);
    }

    @Override
    public MediaAsset asset(String assetId) {
        lookups++;
        MediaAsset asset = lookups > 1 && later.containsKey(assetId) ? later.get(assetId) : assets.get(assetId);
        if (asset == null) {
            throw AppException.notFound("media.asset-not-found");
        }
        return asset;
    }

    /** An asset as media-service describes it once it is READY: 3840x2160 with a thumbnail and the full picture. */
    static MediaAsset ready(String id, String ownerId, String purpose) {
        List<MediaAsset.Variant> variants = List.of(
                new MediaAsset.Variant("THUMBNAIL", "http://localhost:9000/m/t.webp", 320, 180),
                new MediaAsset.Variant("FULL", "http://localhost:9000/m/f.webp", 3840, 2160));
        String blurhash = "LKO2?U%2Tw=w]~RBVZRi};RPxuwH";
        return new MediaAsset(id, ownerId, purpose, "READY", 3840, 2160, blurhash, List.of("#2b3a2f"), variants);
    }

    /** An asset that is not READY (PROCESSING, REJECTED, ...): it has no size, no variants and no palette. */
    static MediaAsset unfinished(String id, String ownerId, String status) {
        return new MediaAsset(id, ownerId, "WALLPAPER", status, null, null, null, List.of(), List.of());
    }
}
