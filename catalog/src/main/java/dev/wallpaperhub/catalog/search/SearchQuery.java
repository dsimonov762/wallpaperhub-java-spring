package dev.wallpaperhub.catalog.search;

import java.util.List;

/**
 * What {@code GET /wallpapers/search} asks for, validated.
 *
 * @param text 1 to 100 characters
 * @param autocomplete match {@code text} as a prefix of the title, no facets
 * @param category null: any
 * @param tags all of them must be on the wallpaper
 * @param facets the {@code FacetKey}s asked for ({@code CATEGORY}, {@code TAG}), in request order, each once
 * @param page zero-based
 */
public record SearchQuery(
        String text,
        boolean autocomplete,
        String category,
        List<String> tags,
        List<String> facets,
        int page,
        int size) {}
