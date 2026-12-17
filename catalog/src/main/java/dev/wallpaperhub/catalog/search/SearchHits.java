package dev.wallpaperhub.catalog.search;

import java.util.List;

/**
 * What a search found: the ids of one page in order of relevance (the documents are read from MongoDB, the index holds only what it
 * needs to search), the number of all matches and the facets that were asked for, in request order.
 */
public record SearchHits(List<String> ids, long total, List<Facet> facets) {

    public record Facet(String key, List<Bucket> buckets) {}

    public record Bucket(String value, long count) {}
}
