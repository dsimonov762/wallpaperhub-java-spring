package dev.wallpaperhub.media.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/** The S3 client against the image of the template's Compose file (PGSTY Silo), with the settings of the real service. */
@EnabledIf("dockerAvailable")
class S3ObjectStorageTest {

    // the version of the template's docker-compose.yml
    private static final String IMAGE = "pgsty/silo:RELEASE.2026-11-12T00-00-00Z";
    private static final String USER = "silo-test";
    private static final String PASSWORD = "silo-test-secret";

    private static GenericContainer<?> silo;
    private static S3Client client;
    private static S3ObjectStorage storage;

    static boolean dockerAvailable() {
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (RuntimeException e) {
            return false;
        }
    }

    @BeforeAll
    static void start() {
        silo = new GenericContainer<>(IMAGE)
                .withEnv("MINIO_ROOT_USER", USER)
                .withEnv("MINIO_ROOT_PASSWORD", PASSWORD)
                .withCommand("server", "/data")
                .withExposedPorts(9000)
                .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000));
        silo.start();
        S3Properties properties = new S3Properties(
                "http://" + silo.getHost() + ":" + silo.getMappedPort(9000),
                "us-east-1",
                true,
                USER,
                PASSWORD,
                "originals",
                "public");
        client = new S3Configuration().s3Client(properties);
        client.createBucket(CreateBucketRequest.builder().bucket("originals").build());
        client.createBucket(CreateBucketRequest.builder().bucket("public").build());
        storage = new S3ObjectStorage(client, properties);
    }

    @AfterAll
    static void stop() {
        if (client != null) {
            client.close();
        }
        if (silo != null) {
            silo.stop();
        }
    }

    @Test
    void anObjectIsStoredWithItsTypeAndCacheControlAndCanBeRemoved() {
        byte[] data = {1, 2, 3, 4, 5};

        storage.put(
                Bucket.PUBLIC,
                "avatar/2026/11/ast_X/avatar_48.webp",
                data,
                "image/webp",
                "public, max-age=31536000, immutable");

        var head = client.headObject(HeadObjectRequest.builder()
                .bucket("public")
                .key("avatar/2026/11/ast_X/avatar_48.webp")
                .build());
        assertThat(head.contentType()).isEqualTo("image/webp");
        assertThat(head.cacheControl()).isEqualTo("public, max-age=31536000, immutable");
        byte[] back = client.getObject(
                        GetObjectRequest.builder()
                                .bucket("public")
                                .key("avatar/2026/11/ast_X/avatar_48.webp")
                                .build(),
                        ResponseTransformer.toBytes())
                .asByteArray();
        assertThat(back).isEqualTo(data);

        storage.delete(Bucket.PUBLIC, "avatar/2026/11/ast_X/avatar_48.webp");
        assertThatThrownBy(() -> client.headObject(HeadObjectRequest.builder()
                        .bucket("public")
                        .key("avatar/2026/11/ast_X/avatar_48.webp")
                        .build()))
                .isInstanceOf(NoSuchKeyException.class);
    }

    @Test
    void deletingWhatIsNotThereIsNotAnError() {
        storage.delete(Bucket.ORIGINALS, "no/such/object.png");
    }

    @Test
    void theBucketsAreReachable() {
        assertThat(storage.reachable()).isTrue();
    }
}
