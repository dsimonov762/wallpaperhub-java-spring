package dev.wallpaperhub.catalog.wallpaper;

import java.util.List;

/** {@code Me} of the GraphQL contract: the calling user; the favorites and the wallpapers are fields with arguments of their own. */
public record Me(String id, List<String> roles) {}
