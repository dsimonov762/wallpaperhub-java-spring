package dev.wallpaperhub.platform.idempotency;

import java.util.Map;

/** The first response for an {@code Idempotency-Key}, as it is replayed: status, the headers {@code Location} and {@code ETag} only, and the JSON body. */
public record StoredResponse(int status, Map<String, String> headers, String body) {}
