package dev.wallpaperhub.catalog.wallpaper;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * The body of {@code POST /wallpapers} (CreateWallpaperRequest of catalog.yaml). More than 20 tags is not a constraint of the body
 * but the domain error {@code wallpaper.too-many-tags}, which the service raises.
 */
public record CreateWallpaperRequest(
        @NotNull @Pattern(regexp = "ast_[0-9A-HJKMNP-TV-Z]{26}")
        String assetId,

        @NotNull @Size(min = 1, max = 100) String title,
        @Size(max = 2000) String description,
        List<@Pattern(regexp = "[a-z0-9-]{1,30}") String> tags,

        @NotNull @Pattern(regexp = "NATURE|ABSTRACT|ANIMALS|ARCHITECTURE|SPACE|TECHNOLOGY|MINIMAL|OTHER")
        String category) {}
