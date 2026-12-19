package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.catalog.wallpaper.GraphQlPaging.Connection;
import java.util.List;

/** {@code SearchResult} of the GraphQL contract: a connection of wallpapers and one facet per facet key that was asked for. */
public record SearchResult(Connection wallpapers, List<SearchPageResponse.FacetResponse> facets) {}
