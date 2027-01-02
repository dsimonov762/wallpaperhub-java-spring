package dev.wallpaperhub.platform.wiring;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;

/** The identity provider of the test: serves its public key as a JWKS over HTTP and signs the tokens the tests send. */
final class TestIdentityProvider implements AutoCloseable {

    static final String ISSUER = "http://idp.test/realms/wallpaperhub";
    static final String AUDIENCE = "wallpaperhub-api";

    private final RSAKey signingKey;
    private final HttpServer server;

    TestIdentityProvider() {
        try {
            signingKey = new RSAKeyGenerator(2048).keyID("test-key").generate();
            byte[] jwks = new JWKSet(signingKey.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/jwks", exchange -> {
                try (exchange) {
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, jwks.length);
                    exchange.getResponseBody().write(jwks);
                }
            });
            server.start();
        } catch (IOException | JOSEException e) {
            throw new IllegalStateException("the test identity provider did not start", e);
        }
    }

    String jwksUri() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/jwks";
    }

    /** A token that the service must accept; a test changes the one thing that it wants refused. */
    Token token() {
        return new Token(signingKey);
    }

    /** A key that the service does not know, with the id of the one that it does. */
    static RSAKey strangerKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("test-key").generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }

    static final class Token {

        private final RSAKey key;
        private String issuer = ISSUER;
        private String audience = AUDIENCE;
        private String type = "Bearer";
        private Instant expires = Instant.now().plusSeconds(300);
        private List<String> roles = List.of();
        private RSAKey signWith;

        private Token(RSAKey key) {
            this.key = key;
            this.signWith = key;
        }

        Token issuer(String value) {
            this.issuer = value;
            return this;
        }

        Token audience(String value) {
            this.audience = value;
            return this;
        }

        Token type(String value) {
            this.type = value;
            return this;
        }

        Token expires(Instant value) {
            this.expires = value;
            return this;
        }

        Token roles(String... value) {
            this.roles = List.of(value);
            return this;
        }

        Token signedWith(RSAKey value) {
            this.signWith = value;
            return this;
        }

        String sign() {
            try {
                JWTClaimsSet claims = new JWTClaimsSet.Builder()
                        .issuer(issuer)
                        .subject("user-42")
                        .audience(audience)
                        .issueTime(Date.from(Instant.now()))
                        .expirationTime(Date.from(expires))
                        .claim("typ", type)
                        .claim("realm_access", Map.of("roles", roles))
                        .build();
                JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256)
                        .keyID(key.getKeyID())
                        .build();
                SignedJWT jwt = new SignedJWT(header, claims);
                jwt.sign(new RSASSASigner(signWith));
                return jwt.serialize();
            } catch (JOSEException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
