package dev.wallpaperhub.catalog.wallpaper;

import java.util.List;

/** {@code SearchResult} of catalog.yaml: the pagination fields of README 5.2, the items and one facet per facet asked for. */
public record SearchPageResponse(
        List<WallpaperResponse> items,
        int page,
        int size,
        long totalItems,
        int totalPages,
        List<FacetResponse> facets) {

    /** {@code Facet}: the buckets are the most frequent values first. */
    public record FacetResponse(String key, List<BucketResponse> buckets) {}

    public record BucketResponse(String value, long count) {}
}
