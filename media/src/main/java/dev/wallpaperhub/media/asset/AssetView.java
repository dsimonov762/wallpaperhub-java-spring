package dev.wallpaperhub.media.asset;

/** An asset and its {@code version}, which is the ETag. */
record AssetView(MediaAssetResponse asset, long version) {}
