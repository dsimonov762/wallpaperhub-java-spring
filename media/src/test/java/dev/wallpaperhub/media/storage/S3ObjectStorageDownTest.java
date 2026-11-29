package dev.wallpaperhub.media.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.wallpaperhub.platform.problem.AppException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;

/** Nothing listens on the port: no Docker needed. A storage that cannot be reached is a 503 for a write and "not reachable" for readiness. */
class S3ObjectStorageDownTest {

    private S3Client client;
    private S3ObjectStorage storage;

    @BeforeEach
    void setUp() {
        S3Properties properties = new S3Properties(
                "http://127.0.0.1:1", "us-east-1", true, "key", "secret", "originals", "public");
        client = new S3Configuration().s3Client(properties);
        storage = new S3ObjectStorage(client, properties);
    }

    @AfterEach
    void tearDown() {
        client.close();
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
