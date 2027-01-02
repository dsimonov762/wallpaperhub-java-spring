package dev.wallpaperhub.platform.management;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class JwksReadinessTest {

    @Test
    void isReadyOnlyOnceTheKeysHaveBeenFetchedAndStaysSo() throws IOException {
        AtomicInteger status = new AtomicInteger(503);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/jwks", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(status.get(), -1);
            }
        });
        server.start();
        var readiness =
                new JwksReadiness("http://127.0.0.1:" + server.getAddress().getPort() + "/jwks");
        try {
            assertThat(readiness.ready()).isFalse(); // it answers, but not with the keys

            status.set(200);

            assertThat(readiness.ready()).isTrue();
        } finally {
            server.stop(0);
        }
        assertThat(readiness.ready()).isTrue(); // reached once: a later outage does not count
    }
}
