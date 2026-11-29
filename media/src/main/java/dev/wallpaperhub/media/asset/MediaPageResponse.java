package dev.wallpaperhub.media.asset;

import java.util.List;

/** {@code MediaAssetPage} of media.yaml: the pagination fields of README 5.2 and the items. */
public record MediaPageResponse(List<MediaAssetResponse> items, int page, int size, long totalItems, int totalPages) {}
