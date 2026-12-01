package dev.wallpaperhub.media.pipeline;

/** The moderation hook of README 10 step 6. The one that is installed lets everything through; a real one would look at the pictures. */
@FunctionalInterface
interface Moderation {

    /** Whether the picture may be published. {@code overview} is a small version of it. */
    boolean allows(PendingAsset asset, Raster overview);
}
