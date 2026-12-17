package dev.wallpaperhub.catalog.wallpaper;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** The body of {@code POST /wallpapers/{id}/moderation} (ModerationRequest of catalog.yaml); the reason is shown to the author. */
public record ModerationRequest(
        @NotNull @Pattern(regexp = "APPROVED|REJECTED|REMOVED")
        String decision,

        @Size(max = 500) String reason) {}
