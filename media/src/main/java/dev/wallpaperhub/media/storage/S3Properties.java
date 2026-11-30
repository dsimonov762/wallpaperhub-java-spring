package dev.wallpaperhub.media.storage;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code media.s3.*} in application.yml; the values are the {@code S3_*} variables of SERVICE-SPEC section 3.
 *
 * @param endpoint {@code S3_ENDPOINT}, for example {@code http://s3:9000}
 * @param pathStyle {@code S3_PATH_STYLE}: {@code endpoint/bucket/key} instead of {@code bucket.endpoint/key}, which Silo and MinIO need
 */
@ConfigurationProperties("media.s3")
public record S3Properties(
        String endpoint,
        @DefaultValue("us-east-1") String region,
        @DefaultValue("true") boolean pathStyle,
        String accessKey,
        String secretKey,
        String bucketOriginals,
        String bucketPublic) {

    /** Without the keys: a secret never appears in a log line (AGENTS.md rule 7), and Spring prints a properties object when binding fails. */
    @Override
    public String toString() {
        return "S3Properties[endpoint=" + endpoint + ", region=" + region + ", pathStyle=" + pathStyle
                + ", bucketOriginals=" + bucketOriginals + ", bucketPublic=" + bucketPublic + "]";
    }

    String bucketName(Bucket bucket) {
        return bucket == Bucket.ORIGINALS ? bucketOriginals : bucketPublic;
    }
}
