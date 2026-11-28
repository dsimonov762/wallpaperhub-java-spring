package dev.wallpaperhub.account.outbox;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.avro.Schema;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the newest schema of {@code <topic>-value} from the Schema Registry REST API ({@code GET /subjects/{subject}/versions/latest}).
 * The answer is kept for {@code ttl}, so the relay asks the registry about once a minute per topic, not once per event. When a
 * refresh fails, the last answer is used as long as there is one: a registry that is down for a while must not stop the events
 * whose schema is known (the schemas are registered by schema-registry-init, from contracts/avro, before the services start).
 */
public class SchemaRegistryClient implements SchemaLookup {

    private record Cached(Registered registered, Instant fetchedAt) {}

    private final HttpClient http;
    private final String baseUrl;
    private final Duration ttl;
    private final Clock clock;
    private final JsonMapper mapper;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public SchemaRegistryClient(String baseUrl, Duration ttl, Clock clock, JsonMapper mapper) {
        this.http =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.ttl = ttl;
        this.clock = clock;
        this.mapper = mapper;
    }

    @Override
    public Registered latest(String topic) throws IOException {
        Cached cached = cache.get(topic);
        Instant now = clock.instant();
        if (cached != null && Duration.between(cached.fetchedAt(), now).compareTo(ttl) < 0) {
            return cached.registered();
        }
        try {
            Registered fresh = fetch(topic);
            cache.put(topic, new Cached(fresh, now));
            return fresh;
        } catch (IOException | RuntimeException e) {
            if (cached != null) {
                return cached
                        .registered(); // the registry is not reachable: the schema that we know is still the newest we
                // know
            }
            throw e instanceof IOException io ? io : new IOException(e);
        }
    }

    private Registered fetch(String topic) throws IOException {
        String subject = URLEncoder.encode(topic + "-value", StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/subjects/" + subject + "/versions/latest"))
                .timeout(Duration.ofSeconds(3))
                .header("Accept", "application/vnd.schemaregistry.v1+json")
                .GET()
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while asking Schema Registry for " + topic, e);
        }
        if (response.statusCode() != 200) {
            throw new IOException("Schema Registry answered " + response.statusCode() + " for the subject of " + topic);
        }
        Map<?, ?> body = mapper.readValue(response.body(), Map.class);
        Object id = body.get("id");
        Object schema = body.get("schema");
        if (!(id instanceof Number number) || !(schema instanceof String text)) {
            throw new IOException("Schema Registry answered without id and schema for " + topic);
        }
        return new Registered(number.intValue(), new Schema.Parser().parse(text));
    }
}
