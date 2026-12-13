package dev.wallpaperhub.catalog.wallpaper;

import dev.wallpaperhub.platform.idempotency.IdempotencyKey;
import dev.wallpaperhub.platform.idempotency.IdempotencyStore;
import dev.wallpaperhub.platform.idempotency.IdempotentOperation;
import dev.wallpaperhub.platform.idempotency.StoredResponse;
import java.net.URI;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /wallpapers} with the {@code Idempotency-Key} of the contract (README 5.2). Without a key the wallpaper is created as it
 * is. With a key, the same request again (same caller, same body) gets the first {@code 201} back and creates nothing a second time;
 * the same key for another request is {@code 409 idempotency.key-reused}, and while the first request still runs {@code 409
 * idempotency.in-progress}. Only a wallpaper that was created is remembered: a request that failed (media or account down, an asset
 * that is not yours) gives the key back, so the client's retry runs again.
 *
 * <p>The key belongs to the caller: {@code idem:catalog:{user id}:{key}}. Without a key a retry is not a replay: it meets the unique
 * asset and gets {@code 409 wallpaper.asset-already-used}.
 */
@Component
class IdempotentWallpapers {

    private final WallpaperService service;
    private final IdempotentOperation idempotent;
    private final JsonMapper mapper;

    IdempotentWallpapers(WallpaperService service, IdempotencyStore store, JsonMapper mapper) {
        this.service = service;
        this.idempotent = new IdempotentOperation(store);
        this.mapper = mapper;
    }

    ResponseEntity<WallpaperResponse> create(String callerId, CreateWallpaperRequest request, String key) {
        return idempotent.run(
                callerId,
                key,
                () -> requestHash(request),
                () -> created(service.create(callerId, request)),
                this::remember,
                this::replay);
    }

    private static ResponseEntity<WallpaperResponse> created(WallpaperView view) {
        URI location = URI.create("/api/v1/wallpapers/" + view.wallpaper().id());
        return ResponseEntity.created(location)
                .eTag(Long.toString(view.version()))
                .body(view.wallpaper());
    }

    private StoredResponse remember(ResponseEntity<WallpaperResponse> answer) {
        String location = answer.getHeaders().getFirst(HttpHeaders.LOCATION);
        String etag = answer.getHeaders().getFirst(HttpHeaders.ETAG);
        Map<String, String> headers = Map.of(HttpHeaders.LOCATION, location, HttpHeaders.ETAG, etag);
        return new StoredResponse(201, headers, mapper.writeValueAsString(answer.getBody()));
    }

    private ResponseEntity<WallpaperResponse> replay(StoredResponse response) {
        return ResponseEntity.created(URI.create(response.headers().get(HttpHeaders.LOCATION)))
                .header(HttpHeaders.ETAG, response.headers().get(HttpHeaders.ETAG))
                .body(mapper.readValue(response.body(), WallpaperResponse.class));
    }

    /** The identity of the request: what it asks for. The tags count in the order they were sent. */
    static String requestHash(CreateWallpaperRequest request) {
        String tags = request.tags() == null ? "" : String.join(",", request.tags());
        String identity = String.join(
                "\n",
                "POST /api/v1/wallpapers",
                request.assetId(),
                request.title(),
                String.valueOf(request.description()),
                tags,
                request.category());
        return IdempotencyKey.requestHash(identity);
    }
}
