package dev.wallpaperhub.media.pipeline;

/** One entry of the queue: the asset to process and how often it was tried. */
public record Job(String assetId, int attempt) {}
