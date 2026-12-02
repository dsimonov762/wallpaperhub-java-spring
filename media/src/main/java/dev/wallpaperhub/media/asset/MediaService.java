package dev.wallpaperhub.media.asset;

import dev.wallpaperhub.media.MediaProperties;
import dev.wallpaperhub.media.storage.Bucket;
import dev.wallpaperhub.media.storage.ObjectStorage;
import dev.wallpaperhub.media.storage.PresignedUrl;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ValidationFailedException;
import dev.wallpaperhub.platform.problem.ValidationFailedException.Issue;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** The read side of media-service: one asset, and the caller's own assets. */
@Service
class MediaService {

    /** {@code AssetId} of common.yaml: {@code ast_} and a ULID. */
    private static final Pattern ASSET_ID = Pattern.compile("^ast_[0-9A-HJKMNP-TV-Z]{26}$");

    private static final String ORIGINAL = "ORIGINAL";

    private final MediaRepository repository;
    private final MediaProperties properties;
    private final JsonMapper mapper;
    private final ObjectStorage storage;

    MediaService(MediaRepository repository, MediaProperties properties, JsonMapper mapper, ObjectStorage storage) {
        this.repository = repository;
        this.properties = properties;
        this.mapper = mapper;
        this.storage = storage;
    }

    /**
     * The asset for its owner, or for a caller with the {@code internal} role (catalog and account verify assets with a
     * client-credentials token). An id that cannot be an asset id does not exist: 404 without asking the database.
     *
     * @param subject the {@code sub} of the token, compared with the owner as text
     */
    @Transactional(readOnly = true)
    AssetView get(String id, String subject, boolean internal) {
        if (!ASSET_ID.matcher(id).matches()) {
            throw notFound();
        }
        AssetRow row = repository.find(id).orElseThrow(MediaService::notFound);
        if (!internal && !row.ownerId().toString().equalsIgnoreCase(subject)) {
            throw AppException.forbidden("media.asset-not-owned");
        }
        List<VariantRow> variants = repository.variants(List.of(id));
        return new AssetView(response(row, variants), row.version());
    }

    /**
     * A time-limited URL for one rendition: {@code ORIGINAL} (the only way to reach the private original) or the {@code kind} of a variant.
     * The owner only: the internal role does not help here.
     */
    PresignedUrl presign(String id, String subject, String variant, Duration validity) {
        AssetRow row = owned(id, subject);
        if (ORIGINAL.equals(variant)) {
            return storage.presign(Bucket.ORIGINALS, row.originalKey(), validity);
        }
        List<VariantRow> variants = repository.variants(List.of(id));
        for (VariantRow candidate : variants) {
            if (candidate.kind().equals(variant)) {
                return storage.presign(Bucket.PUBLIC, candidate.key(), validity);
            }
        }
        List<String> allowed = new ArrayList<>(List.of(ORIGINAL));
        variants.forEach(v -> allowed.add(v.kind()));
        throw new ValidationFailedException(
                List.of(new Issue("variant", "OneOf", Map.of("allowed", String.join(", ", allowed)))));
    }

    /**
     * Deletes the original and every variant from object storage, then the row (its variants go with it). The objects first: if the storage fails
     * the asset is still there and the same request can be repeated (deleting an object that is gone is not an error); the other order
     * would leave objects that nothing points to. Owner only. Not transactional: no connection is held while the storage is called.
     */
    void delete(String id, String subject) {
        AssetRow row = owned(id, subject);
        for (VariantRow variant : repository.variants(List.of(id))) {
            storage.delete(Bucket.PUBLIC, variant.key());
        }
        storage.delete(Bucket.ORIGINALS, row.originalKey());
        repository.delete(id, row.ownerId());
    }

    private AssetRow owned(String id, String subject) {
        if (!ASSET_ID.matcher(id).matches()) {
            throw notFound();
        }
        AssetRow row = repository.find(id).orElseThrow(MediaService::notFound);
        if (!row.ownerId().toString().equalsIgnoreCase(subject)) {
            throw AppException.forbidden("media.asset-not-owned");
        }
        return row;
    }

    @Transactional(readOnly = true)
    MediaPageResponse list(UUID owner, String purpose, String status, boolean newestFirst, int page, int size) {
        MediaRepository.Slice slice = repository.list(owner, purpose, status, newestFirst, page, size);
        Map<String, List<VariantRow>> variants =
                repository.variants(slice.items().stream().map(AssetRow::id).toList()).stream()
                        .collect(Collectors.groupingBy(VariantRow::assetId));
        List<MediaAssetResponse> items = slice.items().stream()
                .map(row -> response(row, variants.getOrDefault(row.id(), List.of())))
                .toList();
        int totalPages = (int) ((slice.total() + size - 1) / size);
        return new MediaPageResponse(items, page, size, slice.total(), totalPages);
    }

    private MediaAssetResponse response(AssetRow row, List<VariantRow> variants) {
        Function<VariantRow, MediaVariantResponse> variant = v -> new MediaVariantResponse(
                v.kind(), properties.urlOf(v.key()), v.width(), v.height(), v.format(), v.sizeBytes());
        return new MediaAssetResponse(
                row.id(),
                row.ownerId(),
                row.purpose(),
                row.status(),
                row.contentType(),
                row.sizeBytes(),
                row.width(),
                row.height(),
                row.blurhash(),
                List.of(mapper.readValue(row.palette(), String[].class)),
                variants.stream().map(variant).toList(),
                row.rejectReason(),
                row.createdAt(),
                row.updatedAt());
    }

    private static AppException notFound() {
        return AppException.notFound("media.asset-not-found");
    }

    /** The values of the {@code sort} parameter of {@code GET /media}; anything else is {@code pagination.sort-not-allowed}. */
    static boolean newestFirst(String sort) {
        if (sort == null || sort.isBlank() || sort.strip().equals("createdAt,desc")) {
            return true;
        }
        if (sort.strip().equals("createdAt,asc")) {
            return false;
        }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("field", sort.split(",", 2)[0]);
        args.put("allowed", "createdAt,desc, createdAt,asc");
        throw new AppException(400, "validation-failed", "pagination.sort-not-allowed", args);
    }
}
