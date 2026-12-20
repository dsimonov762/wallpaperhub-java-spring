package dev.wallpaperhub.catalog.collection;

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
 * {@code POST /collections} with the {@code Idempotency-Key} of the contract (README 5.2), the way {@code POST /wallpapers} has it: the
 * same request again (same caller, same body) gets the first {@code 201} back and creates nothing a second time; the same key for another
 * request is {@code 409 idempotency.key-reused}, and while the first request still runs {@code 409 idempotency.in-progress}. Without a
 * key every request creates a collection. The key belongs to the caller ({@code idem:catalog:{user id}:{key}}, shared with wallpapers:
 * one key is one request, whatever it asked for, so it cannot be reused for the other).
 */
@Component
class IdempotentCollections {

    private final CollectionService service;
    private final IdempotentOperation idempotent;
    private final JsonMapper mapper;

    IdempotentCollections(CollectionService service, IdempotencyStore store, JsonMapper mapper) {
        this.service = service;
        this.idempotent = new IdempotentOperation(store);
        this.mapper = mapper;
    }

    ResponseEntity<CollectionResponse> create(String ownerId, CollectionRequest request, String key) {
        return idempotent.run(
                ownerId,
                key,
                () -> requestHash(request),
                () -> created(service.create(ownerId, request)),
                this::remember,
                this::replay);
    }

    private static ResponseEntity<CollectionResponse> created(CollectionView view) {
        URI location = URI.create("/api/v1/collections/" + view.collection().id());
        return ResponseEntity.created(location)
                .eTag(Long.toString(view.version()))
                .body(view.collection());
    }

    private StoredResponse remember(ResponseEntity<CollectionResponse> answer) {
        String location = answer.getHeaders().getFirst(HttpHeaders.LOCATION);
        String etag = answer.getHeaders().getFirst(HttpHeaders.ETAG);
        Map<String, String> headers = Map.of(HttpHeaders.LOCATION, location, HttpHeaders.ETAG, etag);
        return new StoredResponse(201, headers, mapper.writeValueAsString(answer.getBody()));
    }

    private ResponseEntity<CollectionResponse> replay(StoredResponse response) {
        return ResponseEntity.created(URI.create(response.headers().get(HttpHeaders.LOCATION)))
                .header(HttpHeaders.ETAG, response.headers().get(HttpHeaders.ETAG))
                .body(mapper.readValue(response.body(), CollectionResponse.class));
    }

    /** The identity of the request: what it asks for. The ids count in the order they were sent. */
    static String requestHash(CollectionRequest request) {
        String ids = request.wallpaperIds() == null ? "" : String.join(",", request.wallpaperIds());
        String description = String.valueOf(request.description());
        String identity = String.join("\n", "POST /api/v1/collections", request.title(), description, ids);
        return IdempotencyKey.requestHash(identity);
    }
}
