package dev.wallpaperhub.media.storage;

import dev.wallpaperhub.platform.problem.AppException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;

/** {@link ObjectStorage} on an S3 API: the AWS SDK for Java v2 against Silo (or any S3). */
public class S3ObjectStorage implements ObjectStorage {

    private static final Logger LOG = LoggerFactory.getLogger(S3ObjectStorage.class);

    private final S3Client s3;
    private final S3Presigner presigner;
    private final S3Properties properties;

    public S3ObjectStorage(S3Client s3, S3Presigner presigner, S3Properties properties) {
        this.s3 = s3;
        this.presigner = presigner;
        this.properties = properties;
    }

    @Override
    public void put(Bucket bucket, String key, byte[] data, String contentType, String cacheControl) {
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(properties.bucketName(bucket))
                .key(key)
                .contentType(contentType)
                .cacheControl(cacheControl)
                .build();
        try {
            s3.putObject(request, RequestBody.fromBytes(data));
        } catch (SdkException e) {
            throw unavailable("put", e);
        }
    }

    @Override
    public void download(Bucket bucket, String key, Path target) {
        GetObjectRequest request = GetObjectRequest.builder()
                .bucket(properties.bucketName(bucket))
                .key(key)
                .build();
        try {
            s3.getObject(request, ResponseTransformer.toFile(target));
        } catch (NoSuchKeyException e) {
            throw new ObjectNotFoundException("no object " + bucket + "/" + key);
        } catch (SdkException e) {
            throw unavailable("download", e);
        }
    }

    @Override
    public void scan(Bucket bucket, Consumer<StoredObject> visitor) {
        ListObjectsV2Request request = ListObjectsV2Request.builder()
                .bucket(properties.bucketName(bucket))
                .build();
        try {
            for (S3Object object : s3.listObjectsV2Paginator(request).contents()) {
                visitor.accept(new StoredObject(object.key(), object.lastModified(), object.size()));
            }
        } catch (SdkException e) {
            throw unavailable("list", e);
        }
    }

    @Override
    public void delete(Bucket bucket, String key) {
        try {
            s3.deleteObject(DeleteObjectRequest.builder()
                    .bucket(properties.bucketName(bucket))
                    .key(key)
                    .build());
        } catch (SdkException e) {
            throw unavailable("delete", e);
        }
    }

    @Override
    public PresignedUrl presign(Bucket bucket, String key, Duration validity) {
        try {
            PresignedGetObjectRequest presigned = presigner.presignGetObject(GetObjectPresignRequest.builder()
                    .signatureDuration(validity)
                    .getObjectRequest(GetObjectRequest.builder()
                            .bucket(properties.bucketName(bucket))
                            .key(key)
                            .build())
                    .build());
            return new PresignedUrl(presigned.url().toString(), presigned.expiration());
        } catch (SdkException e) {
            throw unavailable("presign", e);
        }
    }

    @Override
    public boolean reachable() {
        try {
            for (Bucket bucket : Bucket.values()) {
                s3.headBucket(HeadBucketRequest.builder()
                        .bucket(properties.bucketName(bucket))
                        .build());
            }
            return true;
        } catch (SdkException e) {
            return false;
        }
    }

    /** The cause goes to the log (its message names no secret: the SDK never puts the keys in one), not to the caller. */
    private static AppException unavailable(String operation, SdkException cause) {
        LOG.warn("object storage {} failed: {}: {}", operation, cause.getClass().getSimpleName(), cause.getMessage());
        return AppException.dependencyDown("storage");
    }
}
