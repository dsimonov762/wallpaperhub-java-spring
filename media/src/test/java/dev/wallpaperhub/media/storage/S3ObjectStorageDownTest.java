package dev.wallpaperhub.media.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.wallpaperhub.media.MediaProperties;
import dev.wallpaperhub.platform.problem.AppException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/** Nothing listens on the port: no Docker needed. A storage that cannot be reached is a 503 for a write and "not reachable" for readiness. */
class S3ObjectStorageDownTest {

    private S3Client client;
    private S3Presigner presigner;
    private S3ObjectStorage storage;

    @BeforeEach
    void setUp() {
        S3Properties properties =
                new S3Properties("http://127.0.0.1:1", "us-east-1", true, "key", "secret", "originals", "public");
        S3Configuration configuration = new S3Configuration();
        client = configuration.s3Client(properties);
        // the public address is not the one the service reaches the storage at (here: nothing listens at either)
        presigner = configuration.s3Presigner(properties, new MediaProperties("http://localhost:9000/public"));
        storage = new S3ObjectStorage(client, presigner, properties);
    }

    @AfterEach
    void tearDown() {
        client.close();
        presigner.close();
    }

    @Test
    void aPresignedUrlNeedsNoStorageAndNamesThePublicAddress() {
        PresignedUrl url =
                storage.presign(Bucket.ORIGINALS, "avatar/2026/11/ast_X/original.png", Duration.ofMinutes(5));

        assertThat(url.url())
                .startsWith("http://localhost:9000/originals/avatar/2026/11/ast_X/original.png?")
                .contains("X-Amz-Expires=300", "X-Amz-Signature=")
                .doesNotContain("127.0.0.1")
                .doesNotContain("secret");
        assertThat(url.expiresAt())
                .isAfter(Instant.now().plusSeconds(290))
                .isBefore(Instant.now().plusSeconds(310));
    }

    @Test
    void thePublicEndpointIsTheSchemeAndAuthorityOfThePublicBaseUrl() {
        assertThat(S3Configuration.publicEndpoint("http://localhost:9000/wallpaperhub-media"))
                .hasToString("http://localhost:9000");
        assertThat(S3Configuration.publicEndpoint("https://cdn.example.org/media/"))
                .hasToString("https://cdn.example.org");
    }

    @Test
    void aDownloadIsA503NotAMissingObject(@TempDir Path directory) {
        Path target = directory.resolve("original");

        assertThatThrownBy(() -> storage.download(Bucket.ORIGINALS, "a/b.png", target))
                .isInstanceOfSatisfying(
                        AppException.class, e -> assertThat(e.status()).isEqualTo(503));
    }

    @Test
    void aScanIsA503() {
        assertThatThrownBy(() -> storage.scan(Bucket.PUBLIC, object -> {}))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(503);
                    assertThat(e.code()).isEqualTo("upstream.unavailable");
                });
    }

    @Test
    void aWriteIsA503() {
        assertThatThrownBy(() -> storage.put(Bucket.ORIGINALS, "a/b.png", new byte[] {1}, "image/png", null))
                .isInstanceOfSatisfying(AppException.class, e -> {
                    assertThat(e.status()).isEqualTo(503);
                    assertThat(e.code()).isEqualTo("upstream.unavailable");
                });
    }

    @Test
    void readinessSaysNo() {
        assertThat(storage.reachable()).isFalse();
        assertThat(new S3Readiness(storage).ready()).isFalse();
    }

    @Test
    void theSecretIsNotInTheTextOfTheProperties() {
        S3Properties properties =
                new S3Properties("http://s3:9000", "us-east-1", true, "key", "s3cr3t-value", "o", "p");

        assertThat(properties.toString()).doesNotContain("s3cr3t-value").contains("http://s3:9000");
    }
}
