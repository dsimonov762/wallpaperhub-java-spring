package dev.wallpaperhub.catalog.wallpaper;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * The body of {@code PUT /wallpapers/{id}} (ReplaceWallpaperRequest of catalog.yaml): the editable fields as a whole, so a
 * {@code description} or {@code tags} that is left out is reset (to nothing and to an empty list). More than 20 tags is the domain
 * error {@code wallpaper.too-many-tags}, which the service raises.
 */
public record ReplaceWallpaperRequest(
        @NotNull @Size(min = 1, max = 100) String title,
        @Size(max = 2000) String description,
        List<@Pattern(regexp = "[a-z0-9-]{1,30}") String> tags,

        @NotNull @Pattern(regexp = "NATURE|ABSTRACT|ANIMALS|ARCHITECTURE|SPACE|TECHNOLOGY|MINIMAL|OTHER")
        String category) {}
