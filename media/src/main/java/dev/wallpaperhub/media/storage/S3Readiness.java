package dev.wallpaperhub.media.storage;

import dev.wallpaperhub.platform.management.ReadinessCheck;

/**
 * The storage has been reachable at least once (SERVICE-SPEC section 2), like the signing keys. After that an outage does not take the
 * service out of rotation: reads of {@code GET /media} do not need S3 (chaos scenario s3-down), only uploads do, and they answer 503.
 */
class S3Readiness implements ReadinessCheck {

    private final ObjectStorage storage;
    private volatile boolean reached;

    S3Readiness(ObjectStorage storage) {
        this.storage = storage;
    }

    @Override
    public String name() {
        return "s3";
    }

    @Override
    public boolean ready() {
        if (!reached) {
            reached = storage.reachable();
        }
        return reached;
    }
}
