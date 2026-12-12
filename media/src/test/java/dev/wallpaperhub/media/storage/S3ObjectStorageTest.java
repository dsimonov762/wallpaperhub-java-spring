package dev.wallpaperhub.media.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.wallpaperhub.media.MediaProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/** The S3 client against the image of the template's Compose file (PGSTY Silo), with the settings of the real service. */
@EnabledIf("dockerAvailable")
class S3ObjectStorageTest {

    // the version of the template's docker-compose.yml
    private static final String IMAGE = "pgsty/silo:RELEASE.2026-11-12T00-00-00Z";
    private static final String USER = "silo-test";
    private static final String PASSWORD = "silo-test-secret";

    private static GenericContainer<?> silo;
    private static S3Client client;
    private static S3Presigner presigner;
    private static S3ObjectStorage storage;

    static boolean dockerAvailable() {
        // the first container of a JVM (Ryuk) sometimes cannot be reached for a while, and Testcontainers then says "no
        // Docker":
        // ask again before the tests skip themselves without a word
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                if (DockerClientFactory.instance().isDockerAvailable()) {
                    return true;
                }
            } catch (RuntimeException e) {
                // not available this time
            }
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    @BeforeAll
    static void start() {
        silo = new GenericContainer<>(IMAGE)
                .withEnv("MINIO_ROOT_USER", USER)
                .withEnv("MINIO_ROOT_PASSWORD", PASSWORD)
                .withCommand("server", "/data")
                .withExposedPorts(9000)
                .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000));
        // a container whose mapped port never answers is replaced: three attempts of 30 s each
        silo.withStartupAttempts(3).withStartupTimeout(Duration.ofSeconds(30));
        silo.start();
        S3Properties properties = new S3Properties(
                "http://" + silo.getHost() + ":" + silo.getMappedPort(9000),
                "us-east-1",
                true,
                USER,
                PASSWORD,
                "originals",
                "public");
        S3Configuration configuration = new S3Configuration();
        client = configuration.s3Client(properties);
        // here the public address is the one of the container: the test fetches the URL itself
        presigner = configuration.s3Presigner(properties, new MediaProperties(properties.endpoint() + "/public"));
        createBucket("originals");
        createBucket("public");
        storage = new S3ObjectStorage(client, presigner, properties);
    }

    /** The first request to a server that has just started can be slower than the 6 s of the client: ask again before failing. */
    private static void createBucket(String name) {
        for (int attempt = 1; ; attempt++) {
            try {
                client.createBucket(CreateBucketRequest.builder().bucket(name).build());
                return;
            } catch (BucketAlreadyOwnedByYouException e) {
                return; // an earlier attempt reached the server after all
            } catch (SdkClientException e) {
                if (attempt == 5) {
                    throw e;
                }
            }
        }
    }

    @AfterAll
    static void stop() {
        if (client != null) {
            client.close();
        }
        if (presigner != null) {
            presigner.close();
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
    void aScanListsTheObjectsOfOneBucketAndTheVisitorMayRemoveThem() {
        storage.put(Bucket.ORIGINALS, "scan/a.png", new byte[] {1, 2, 3}, "image/png", null);
        storage.put(Bucket.ORIGINALS, "scan/b/c.png", new byte[] {4}, "image/png", null);
        storage.put(Bucket.PUBLIC, "scan/other-bucket.webp", new byte[] {5}, "image/webp", null);

        List<StoredObject> seen = new ArrayList<>();
        storage.scan(Bucket.ORIGINALS, object -> {
            if (object.key().startsWith("scan/")) {
                seen.add(object);
                storage.delete(Bucket.ORIGINALS, object.key());
            }
        });

        assertThat(seen).extracting(StoredObject::key).containsExactlyInAnyOrder("scan/a.png", "scan/b/c.png");
        assertThat(seen).extracting(StoredObject::sizeBytes).containsExactlyInAnyOrder(3L, 1L);
        assertThat(seen)
                .extracting(StoredObject::lastModified)
                .allSatisfy(modified -> assertThat(modified)
                        .isBetween(
                                Instant.now().minusSeconds(600), Instant.now().plusSeconds(600)));
        List<String> left = new ArrayList<>();
        storage.scan(Bucket.ORIGINALS, object -> left.add(object.key()));
        assertThat(left).noneMatch(key -> key.startsWith("scan/"));
        storage.delete(Bucket.PUBLIC, "scan/other-bucket.webp");
    }

    @Test
    void aPresignedUrlReadsAPrivateObjectWithoutCredentials() throws Exception {
        byte[] data = {9, 8, 7, 6};
        storage.put(Bucket.ORIGINALS, "wallpaper/2026/11/ast_Y/original.png", data, "image/png", null);

        PresignedUrl url =
                storage.presign(Bucket.ORIGINALS, "wallpaper/2026/11/ast_Y/original.png", Duration.ofMinutes(2));

        HttpResponse<byte[]> response = HttpClient.newHttpClient()
                .send(HttpRequest.newBuilder(URI.create(url.url())).build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(data);
        // the same object without the signature is refused
        HttpResponse<byte[]> bare = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(
                                        url.url().substring(0, url.url().indexOf('?'))))
                                .build(),
                        HttpResponse.BodyHandlers.ofByteArray());
        assertThat(bare.statusCode()).isEqualTo(403);
    }

    @Test
    void anObjectCanBeDownloadedIntoAFile(@TempDir Path directory) throws IOException {
        byte[] data = {1, 2, 3, 4, 5};
        storage.put(Bucket.ORIGINALS, "wallpaper/2026/11/ast_Z/original.png", data, "image/png", null);
        Path target = directory.resolve("original");

        storage.download(Bucket.ORIGINALS, "wallpaper/2026/11/ast_Z/original.png", target);

        assertThat(Files.readAllBytes(target)).isEqualTo(data);
    }

    @Test
    void anObjectThatIsNotThereCannotBeDownloaded(@TempDir Path directory) {
        Path target = directory.resolve("original");

        assertThatThrownBy(() -> storage.download(Bucket.ORIGINALS, "no/such/object.png", target))
                .isInstanceOf(ObjectNotFoundException.class);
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
