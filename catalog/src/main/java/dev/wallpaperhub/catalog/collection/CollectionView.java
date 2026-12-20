package dev.wallpaperhub.catalog.collection;

/** A collection and its {@code version}, which is the ETag. */
record CollectionView(CollectionResponse collection, long version) {}
