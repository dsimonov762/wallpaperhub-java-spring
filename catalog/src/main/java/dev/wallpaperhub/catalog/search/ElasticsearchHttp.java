package dev.wallpaperhub.catalog.search;

import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.Semaphore;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The calls to Elasticsearch's REST API with {@code java.net.http.HttpClient} (the OpenTelemetry agent instruments it, so a call is a
 * span of the trace): bounded in time, one retry for a call that did not get through, at most {@code bulkhead} calls at once, behind a
 * circuit breaker. The search and the index writes each have their own instance, so a flood of one cannot open the breaker of the other.
 * Anything that is not a usable answer is a {@link SearchUnavailableException}.
 */
final class ElasticsearchHttp {

    private static final Logger LOG = LoggerFactory.getLogger(ElasticsearchHttp.class);

    private final HttpClient http;
    private final String base;
    private final SearchProperties properties;
    private final CircuitBreaker breaker;
    private final Semaphore bulkhead;

    ElasticsearchHttp(SearchProperties properties, CircuitBreaker breaker) {
        this.properties = properties;
        this.breaker = breaker;
        this.bulkhead = new Semaphore(properties.bulkhead());
        String url = properties.url();
        this.base = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.http = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * Posts the body to the path (which may have a query string) and returns what {@code parse} makes of the answer of a {@code 200}.
     * A {@code parse} that throws makes the answer unusable: it is not asked again, and it counts as a failure of the breaker.
     *
     * @param what what the call is for, for the log: "a search", "a bulk write"
     * @throws SearchUnavailableException when there is no usable answer
     */
    <T> T post(String path, String contentType, String body, String what, Function<String, T> parse) {
        return send("POST", path, contentType, body, what, parse);
    }

    /** Like {@link #post}, with the method DELETE (a body in JSON): the end of a scroll. */
    <T> T delete(String path, String body, String what, Function<String, T> parse) {
        return send("DELETE", path, "application/json", body, what, parse);
    }

    private <T> T send(
            String method, String path, String contentType, String body, String what, Function<String, T> parse) {
        if (!bulkhead.tryAcquire()) {
            throw new SearchUnavailableException("too many calls at once");
        }
        try {
            return call(method, path, contentType, body, what, parse);
        } finally {
            bulkhead.release();
        }
    }

    private <T> T call(
            String method, String path, String contentType, String body, String what, Function<String, T> parse) {
        if (!breaker.allow()) {
            throw new SearchUnavailableException("the circuit breaker of Elasticsearch is open");
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(properties.requestTimeout())
                .header("Content-Type", contentType)
                .header("Accept", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body))
                .build();
        String failure = "no try";
        for (int attempt = 0; attempt <= properties.retries(); attempt++) {
            try {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                int status = response.statusCode();
                if (status == 200) {
                    T answer = parse.apply(response.body());
                    breaker.success();
                    return answer;
                }
                failure = "status " + status;
                if (status != 429 && status < 500) {
                    break; // the index or the request is wrong: asking again gives the same
                }
            } catch (IOException e) {
                failure = e.getClass().getSimpleName();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failure = "interrupted";
                break;
            } catch (RuntimeException e) {
                failure = "an answer that cannot be used";
                break;
            }
        }
        breaker.failure();
        LOG.warn("Elasticsearch cannot answer {} ({})", what, failure);
        throw new SearchUnavailableException("Elasticsearch: " + failure);
    }
}
