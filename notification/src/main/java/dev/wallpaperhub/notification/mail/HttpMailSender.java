package dev.wallpaperhub.notification.mail;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link MailSender} for the HTTP API of a mail provider, in the format of SendGrid v3 ({@code POST /v3/mail/send}, a bearer key,
 * {@code 202} when the mail is accepted); the URL is a setting, so another provider with the same format, or a test server, works too.
 *
 * <p>The verdict comes from the status only (the body of an answer may repeat the address and is never read or logged): {@code 2xx}
 * is taken; {@code 400}, {@code 413} and {@code 422} say that this mail will not be taken, whoever sends it; {@code 429} and {@code 5xx}
 * are a provider that is busy or down and may say how long to wait ({@code Retry-After} in seconds); any other status ({@code 401} for
 * a key that is wrong, for example) is a problem on the side of the setup, worth another try and another provider.
 */
public final class HttpMailSender implements MailSender {

    /** The longest wait that a provider can ask for: a larger {@code Retry-After} is cut to this. */
    static final Duration LONGEST_WAIT = Duration.ofMinutes(5);

    private final HttpClient client;
    private final URI url;
    private final String apiKey;
    private final String from;
    private final Duration timeout;
    private final JsonMapper mapper;

    public HttpMailSender(
            HttpClient client, URI url, String apiKey, String from, Duration timeout, JsonMapper mapper) {
        this.client = client;
        this.url = url;
        this.apiKey = apiKey;
        this.from = from;
        this.timeout = timeout;
        this.mapper = mapper;
    }

    @Override
    public void send(MailJob job) {
        HttpRequest request = HttpRequest.newBuilder(url)
                .timeout(timeout)
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body(job)))
                .build();
        HttpResponse<Void> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.discarding());
        } catch (IOException e) {
            String kind = e.getClass().getSimpleName();
            throw new MailFailure("the mail API did not answer: " + kind, true, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MailFailure("the mail API call was interrupted", true, e);
        }
        check(response);
    }

    private String body(MailJob job) {
        Map<String, Object> mail = new LinkedHashMap<>();
        Map<String, Object> to = Map.of("email", job.to());
        mail.put("personalizations", List.of(Map.of("to", List.of(to))));
        mail.put("from", Map.of("email", from));
        mail.put("subject", job.subject());
        mail.put("content", List.of(Map.of("type", "text/plain", "value", job.body())));
        mail.put("headers", Map.of("Auto-Submitted", "auto-generated"));
        return mapper.writeValueAsString(mail);
    }

    private static void check(HttpResponse<Void> response) {
        int status = response.statusCode();
        if (status / 100 == 2) {
            return;
        }
        String why = "the mail API answered " + status;
        boolean never = status == 400 || status == 413 || status == 422;
        if (never) {
            throw new MailFailure(why, false, null);
        }
        Duration wait = Duration.ZERO;
        if (status == 429 || status == 503) {
            wait = retryAfter(response.headers().firstValue("Retry-After").orElse(""));
        }
        throw new MailFailure(why, true, wait, null);
    }

    /** The seconds of a {@code Retry-After} header, cut to {@link #LONGEST_WAIT}; zero for no header or a date (not supported). */
    static Duration retryAfter(String header) {
        try {
            long seconds = Long.parseLong(header.trim());
            Duration wait = Duration.ofSeconds(Math.max(seconds, 0));
            return wait.compareTo(LONGEST_WAIT) > 0 ? LONGEST_WAIT : wait;
        } catch (NumberFormatException e) {
            return Duration.ZERO;
        }
    }
}
