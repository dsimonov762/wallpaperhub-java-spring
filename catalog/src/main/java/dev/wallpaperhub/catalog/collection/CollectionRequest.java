package dev.wallpaperhub.catalog.collection;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * The body of {@code POST /collections} and {@code PUT /collections/{id}} ({@code CollectionRequest} of catalog.yaml). A {@code
 * description} or {@code wallpaperIds} that is left out is empty (a PUT replaces everything). The ids are checked for their form, not
 * for the wallpapers: a collection may list a wallpaper that is gone or not yours to see, and reading the collection shows only the id.
 */
public record CollectionRequest(
        @NotNull @Size(min = 1, max = 100) String title,
        @Size(max = 2000) String description,
        @Size(max = 200) List<@Pattern(regexp = "wp_[0-9A-HJKMNP-TV-Z]{26}") String> wallpaperIds) {}
