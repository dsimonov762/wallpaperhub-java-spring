package dev.wallpaperhub.notification.mail;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The HTTP adapter against a server of the JDK that plays a provider: what it sends, and how each answer is sorted. */
class HttpMailSenderTest {

    private static final String KEY = "sg-secret-key";

    private final JsonMapper mapper = JsonMapper.builder().build();
    private HttpServer server;
    private volatile int status = 202;
    private volatile String retryAfter;
    private volatile long pause;
    private volatile String method;
    private volatile String authorization;
    private volatile String contentType;
    private volatile String received;
    private HttpMailSender sender;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v3/mail/send", exchange -> {
            method = exchange.getRequestMethod();
            authorization = exchange.getRequestHeaders().getFirst("Authorization");
            contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            byte[] bytes = exchange.getRequestBody().readAllBytes();
            received = new String(bytes, StandardCharsets.UTF_8);
            if (pause > 0) {
                sleep(pause);
            }
            if (retryAfter != null) {
                exchange.getResponseHeaders().add("Retry-After", retryAfter);
            }
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
        sender = senderFor(server.getAddress().getPort(), Duration.ofSeconds(2));
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private HttpMailSender senderFor(int port, Duration timeout) {
        HttpClient client = HttpClient.newHttpClient();
        URI url = URI.create("http://127.0.0.1:" + port + "/v3/mail/send");
        return new HttpMailSender(client, url, KEY, "no-reply@wallpaperhub.local", timeout, mapper);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static MailJob job() {
        return new MailJob(
                "eml_1", "u1", "alice@example.org", "Your “Misty” is up", "Hi Alice,\n\nBody ü", 1, "welcome", 0);
    }

    private MailFailure failure() {
        try {
            sender.send(job());
        } catch (MailFailure e) {
            return e;
        }
        throw new AssertionError("the mail was taken");
    }

    @Test
    void theProviderGetsTheMailInTheFormatOfSendGrid() {
        sender.send(job());

        JsonNode mail = mapper.readTree(received);
        assertThat(method).isEqualTo("POST");
        assertThat(authorization).isEqualTo("Bearer " + KEY);
        assertThat(contentType).startsWith("application/json");
        assertThat(mail.at("/personalizations/0/to/0/email").asString()).isEqualTo("alice@example.org");
        assertThat(mail.at("/from/email").asString()).isEqualTo("no-reply@wallpaperhub.local");
        assertThat(mail.at("/subject").asString()).isEqualTo("Your “Misty” is up");
        assertThat(mail.at("/content/0/type").asString()).isEqualTo("text/plain");
        assertThat(mail.at("/content/0/value").asString()).isEqualTo("Hi Alice,\n\nBody ü");
        assertThat(mail.at("/headers/Auto-Submitted").asString()).isEqualTo("auto-generated");
    }

    @Test
    void anyStatusOfTheFamilyOf200TakesTheMail() {
        status = 200;

        sender.send(job());

        assertThat(received).isNotNull();
    }

    @Test
    void aMailTheProviderWillNeverTakeIsRefusedForGood() {
        for (int refused : new int[] {400, 413, 422}) {
            status = refused;

            MailFailure failure = failure();

            assertThat(failure.retryable()).isFalse();
            assertThat(failure.getMessage()).contains(Integer.toString(refused));
        }
    }

    @Test
    void aBusyProviderIsWorthATryLaterAfterTheWaitItAsksFor() {
        status = 429;
        retryAfter = "7";

        MailFailure failure = failure();

        assertThat(failure.retryable()).isTrue();
        assertThat(failure.retryAfter()).isEqualTo(Duration.ofSeconds(7));
    }

    @Test
    void aProviderThatIsDownAndSaysNothingAboutTheWaitIsWorthATryLater() {
        status = 503;

        MailFailure failure = failure();

        assertThat(failure.retryable()).isTrue();
        assertThat(failure.retryAfter()).isEqualTo(Duration.ZERO);
    }

    @Test
    void aServerErrorIsWorthATryLater() {
        status = 500;

        assertThat(failure().retryable()).isTrue();
    }

    @Test
    void aWrongKeyIsAProblemOfTheSetupAndWorthAnotherTry() {
        status = 401;

        MailFailure failure = failure();

        assertThat(failure.retryable()).isTrue();
        assertThat(failure.retryAfter()).isEqualTo(Duration.ZERO);
    }

    @Test
    void aWaitThatIsAskedForOnlyOnA429Or503Counts() {
        status = 500;
        retryAfter = "30";

        assertThat(failure().retryAfter()).isEqualTo(Duration.ZERO);
    }

    @Test
    void aProviderThatDoesNotAnswerAtAllIsWorthATryLater() {
        int port = server.getAddress().getPort();
        server.stop(0);

        sender = senderFor(port, Duration.ofSeconds(2));

        assertThat(failure().retryable()).isTrue();
    }

    @Test
    void aProviderThatAnswersTooSlowlyIsWorthATryLater() {
        pause = 1500;
        sender = senderFor(server.getAddress().getPort(), Duration.ofMillis(300));

        assertThat(failure().retryable()).isTrue();
    }

    @Test
    void theMessageOfAFailureHasNeitherTheKeyNorTheAddressNorTheText() {
        status = 500;

        MailFailure failure = failure();

        assertThat(failure.getMessage()).doesNotContain(KEY);
        assertThat(failure.getMessage()).doesNotContain("alice@example.org");
        assertThat(failure.getMessage()).doesNotContain("Body");
    }

    @Test
    void retryAfterIsReadInSecondsAndCut() {
        assertThat(HttpMailSender.retryAfter("120")).isEqualTo(Duration.ofMinutes(2));
        assertThat(HttpMailSender.retryAfter(" 5 ")).isEqualTo(Duration.ofSeconds(5));
        assertThat(HttpMailSender.retryAfter("999999")).isEqualTo(HttpMailSender.LONGEST_WAIT);
        assertThat(HttpMailSender.retryAfter("-3")).isEqualTo(Duration.ZERO);
        assertThat(HttpMailSender.retryAfter("")).isEqualTo(Duration.ZERO);
        assertThat(HttpMailSender.retryAfter("Wed, 21 Oct 2026 07:28:00 GMT")).isEqualTo(Duration.ZERO);
    }
}
