package dev.wallpaperhub.media.pipeline;

/** {@code media.events.enabled=false}: nothing is published and the service does not need Kafka. */
final class NoAssetEvents implements AssetEvents {

    @Override
    public void finished(String assetId) {
        // events are off
    }

    @Override
    public void deliver(String assetId) {
        // events are off
    }
}
