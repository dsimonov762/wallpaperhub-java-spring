package dev.wallpaperhub.platform.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.jwk.RSAKey;
import dev.wallpaperhub.platform.PlatformProperties;
import dev.wallpaperhub.platform.management.ManagementServer;
import dev.wallpaperhub.platform.problem.ProblemExceptionHandler;
import dev.wallpaperhub.platform.web.PlatformRequestFilter;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * What {@code @PlatformApplication} puts together, tried on a real server: the filter chain, the decoder that checks the
 * tokens against a JWKS, the problem+json answers and the management port. The identity provider is the test's own.
 */
@SpringBootTest(
        classes = WiringApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.config.import=classpath:wallpaperhub-platform.yml",
            "OTEL_SERVICE_NAME=wiring-test",
            "APP_PROFILE=test",
            "OIDC_ISSUER_URI=" + TestIdentityProvider.ISSUER,
            "OIDC_CLIENT_ID=" + TestIdentityProvider.AUDIENCE,
            "HTTP_PORT=0",
            "MGMT_PORT=0"
        })
class PlatformWiringTest {

    private static final TestIdentityProvider IDP = new TestIdentityProvider();

    @DynamicPropertySource
    static void identityProvider(DynamicPropertyRegistry registry) {
        registry.add("OIDC_JWKS_URI", IDP::jwksUri);
    }

    @AfterAll
    static void stopIdentityProvider() {
        IDP.close();
    }

    private final HttpClient client = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private ManagementServer management;

    private HttpResponse<String> call(String method, String path, String token) throws IOException {
        return call(method, port, path, token, Map.of());
    }

    private HttpResponse<String> call(String method, int onPort, String path, String token, Map<String, String> headers)
            throws IOException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + onPort + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        headers.forEach(request::header);
        try {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    private static String contentType(HttpResponse<?> response) {
        return response.headers().firstValue("Content-Type").orElse("");
    }

    @Test
    void theContextHasWhatThePlatformBrings() {
        PlatformProperties properties = context.getBean(PlatformProperties.class);
        assertThat(properties.serviceName()).isEqualTo("wiring-test");
        assertThat(properties.profile()).isEqualTo("test");
        assertThat(properties.oidc().issuerUri()).isEqualTo(TestIdentityProvider.ISSUER);
        assertThat(properties.oidc().clientId()).isEqualTo(TestIdentityProvider.AUDIENCE);
        assertThat(properties.oidc().jwksUri()).isEqualTo(IDP.jwksUri());
        assertThat(context.getBean(ProblemExceptionHandler.class)).isNotNull();
        assertThat(context.getBean(PlatformRequestFilter.class)).isNotNull();
        assertThat(context.getBean(JwtDecoder.class)).isNotNull();
    }

    @Test
    void aValidTokenGetsThroughWithItsSubjectAndItsRealmRoles() throws IOException {
        String token = IDP.token().roles("editor", "admin").sign();

        HttpResponse<String> response = call("GET", "/api/me", token);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("user-42").contains("ROLE_admin").contains("ROLE_editor");
    }

    @Test
    void withoutATokenTheAnswerIsA401ProblemWithTheHeadersOfThePlatform() throws IOException {
        HttpResponse<String> response = call("GET", "/api/me", null);

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(contentType(response)).startsWith("application/problem+json");
        assertThat(response.body()).contains("https://wallpaperhub.dev/problems/unauthorized");
        assertThat(response.headers().firstValue("X-Request-Id")).isPresent();
        assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
    }

    @Test
    void theRequestIdOfTheCallerComesBack() throws IOException {
        String id = UUID.randomUUID().toString();

        HttpResponse<String> response = call("GET", port, "/open/ping", null, Map.of("X-Request-Id", id));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("X-Request-Id")).contains(id);
    }

    @Test
    void aTokenThatBreaksAnyOfTheRulesIsRefused() throws IOException {
        Instant tenMinutesAgo = Instant.now().minusSeconds(600);
        RSAKey stranger = TestIdentityProvider.strangerKey();
        Map<String, String> tokens = new LinkedHashMap<>();
        tokens.put("another issuer", IDP.token().issuer("http://evil.test/").sign());
        tokens.put("another audience", IDP.token().audience("some-other-api").sign());
        tokens.put("an id token", IDP.token().type("ID").sign());
        tokens.put("expired", IDP.token().expires(tenMinutesAgo).sign());
        tokens.put("signed by a stranger", IDP.token().signedWith(stranger).sign());
        tokens.put("not a token", "this.is.not-a-jwt");

        for (Map.Entry<String, String> token : tokens.entrySet()) {
            HttpResponse<String> response = call("GET", "/api/me", token.getValue());

            assertThat(response.statusCode()).as(token.getKey()).isEqualTo(401);
            assertThat(contentType(response)).as(token.getKey()).startsWith("application/problem+json");
        }
    }

    @Test
    void aPublicPathNeedsNoTokenButRefusesABadOne() throws IOException {
        HttpResponse<String> withoutToken = call("GET", "/open/ping", null);
        HttpResponse<String> withBadToken = call("GET", "/open/ping", "this.is.not-a-jwt");

        assertThat(withoutToken.statusCode()).isEqualTo(200);
        assertThat(withBadToken.statusCode()).isEqualTo(401);
    }

    @Test
    void methodSecurityGivesA403ProblemWithoutTheRoleAndLetsTheRoleThrough() throws IOException {
        String editor = IDP.token().roles("editor").sign();
        String admin = IDP.token().roles("admin").sign();

        HttpResponse<String> without = call("GET", "/api/admin", editor);
        HttpResponse<String> with = call("GET", "/api/admin", admin);

        assertThat(without.statusCode()).isEqualTo(403);
        assertThat(contentType(without)).startsWith("application/problem+json");
        assertThat(without.body()).contains("https://wallpaperhub.dev/problems/forbidden");
        assertThat(with.statusCode()).isEqualTo(200);
    }

    @Test
    void aWrongMethodAndAnUnknownPathAreProblemsToo() throws IOException {
        String token = IDP.token().sign();

        HttpResponse<String> wrongMethod = call("POST", "/api/me", token);
        HttpResponse<String> unknown = call("GET", "/api/nothing-here", token);

        assertThat(wrongMethod.statusCode()).isEqualTo(405);
        assertThat(wrongMethod.headers().firstValue("Allow").orElse("")).contains("GET");
        assertThat(contentType(wrongMethod)).startsWith("application/problem+json");
        assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat(contentType(unknown)).startsWith("application/problem+json");
    }

    @Test
    void anUnexpectedFailureIsA500ProblemWithoutTheCause() throws IOException {
        String token = IDP.token().sign();

        HttpResponse<String> response = call("GET", "/api/boom", token);

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(contentType(response)).startsWith("application/problem+json");
        assertThat(response.body()).contains("https://wallpaperhub.dev/problems/internal-error");
        assertThat(response.body()).doesNotContain("kaboom").doesNotContain("secret detail");
    }

    @Test
    void theManagementPortAnswersWithoutATokenAndKnowsWhenTheJwksIsReachable() throws IOException {
        int managementPort = management.boundPort();

        for (String path : new String[] {"/health/live", "/health/startup", "/health/ready"}) {
            HttpResponse<String> response = call("GET", managementPort, path, null, Map.of());

            assertThat(response.statusCode()).as(path).isEqualTo(200);
            assertThat(response.body()).as(path).isEqualTo("{\"status\":\"UP\"}");
        }
        HttpResponse<String> unknown = call("GET", managementPort, "/health/nothing", null, Map.of());
        assertThat(unknown.statusCode()).isEqualTo(404);
    }
}
