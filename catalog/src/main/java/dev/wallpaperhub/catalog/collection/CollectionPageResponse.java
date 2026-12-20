package dev.wallpaperhub.catalog.collection;

import java.util.List;

/** {@code CollectionPage} of catalog.yaml: the pagination fields of README 5.2 and the items. */
public record CollectionPageResponse(
        List<CollectionResponse> items, int page, int size, long totalItems, int totalPages) {}
