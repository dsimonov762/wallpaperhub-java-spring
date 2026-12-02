package dev.wallpaperhub.platform.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The lookup of a schema over the REST API of Schema Registry, against a small local server that answers like it. */
class SchemaRegistryClientTest {

    private static final String TOPIC = "account.user.deleted.v1";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** A clock that the test moves. */
    private static final class TestClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicInteger idRequests = new AtomicInteger();
    private volatile int status = 200;
    private volatile int schemaId = 7;
    private final TestClock clock = new TestClock();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/subjects/" + TOPIC + "-value/versions/latest", exchange -> {
            requests.incrementAndGet();
            String body = status == 200
                    ? JSON.writeValueAsString(Map.of(
                            "subject",
                            TOPIC + "-value",
                            "version",
                            1,
                            "id",
                            schemaId,
                            "schema",
                            ContractSchemas.text(TOPIC)))
                    : "{\"error_code\":" + status + "}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/vnd.schemaregistry.v1+json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.createContext("/schemas/ids/", exchange -> {
            idRequests.incrementAndGet();
            boolean known = exchange.getRequestURI().getPath().endsWith("/7") && status == 200;
            byte[] bytes = (known
                            ? JSON.writeValueAsString(Map.of("schema", ContractSchemas.text(TOPIC)))
                            : "{\"error_code\":40403}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/vnd.schemaregistry.v1+json");
            exchange.sendResponseHeaders(known ? 200 : 404, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private SchemaRegistryClient client() {
        return new SchemaRegistryClient(
                "http://localhost:" + server.getAddress().getPort() + "/", Duration.ofSeconds(60), clock, JSON);
    }

    @Test
    void readsTheIdAndTheSchema() throws IOException {
        SchemaLookup.Registered registered = client().latest(TOPIC);

        assertThat(registered.id()).isEqualTo(7);
        assertThat(registered.schema().getFullName()).isEqualTo("dev.wallpaperhub.account.v1.UserDeleted");
    }

    @Test
    void readsTheSchemaThatAnEventWasWrittenWithByItsIdAndKeepsItForGood() throws IOException {
        SchemaRegistryClient client = client();

        assertThat(client.byId(7).getFullName()).isEqualTo("dev.wallpaperhub.account.v1.UserDeleted");
        status = 500; // the registry fails, the schema of an id cannot have changed
        assertThat(client.byId(7).getFullName()).isEqualTo("dev.wallpaperhub.account.v1.UserDeleted");

        assertThat(idRequests).hasValue(1);
    }

    @Test
    void anIdThatTheRegistryDoesNotKnowIsAnError() {
        assertThatThrownBy(() -> client().byId(99)).isInstanceOf(IOException.class);
    }

    @Test
    void asksAgainOnlyAfterTheTimeToLive() throws IOException {
        SchemaRegistryClient client = client();

        client.latest(TOPIC);
        client.latest(TOPIC);
        assertThat(requests).hasValue(1);

        schemaId = 8;
        clock.advance(Duration.ofSeconds(61));
        assertThat(client.latest(TOPIC).id()).isEqualTo(8);
        assertThat(requests).hasValue(2);
    }

    @Test
    void keepsTheKnownSchemaWhenTheRegistryFailsLater() throws IOException {
        SchemaRegistryClient client = client();
        client.latest(TOPIC);

        status = 500;
        clock.advance(Duration.ofSeconds(61));

        assertThat(client.latest(TOPIC).id()).isEqualTo(7);
    }

    @Test
    void failsWhenThereIsNothingKnownYet() {
        status = 404; // the subject is not registered

        assertThatThrownBy(() -> client().latest(TOPIC)).isInstanceOf(IOException.class);
    }

    @Test
    void failsWhenTheRegistryCannotBeReached() {
        server.stop(0);

        assertThatThrownBy(() -> client().latest(TOPIC)).isInstanceOf(IOException.class);
    }
}
