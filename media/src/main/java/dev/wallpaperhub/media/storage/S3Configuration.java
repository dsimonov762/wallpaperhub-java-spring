package dev.wallpaperhub.media.storage;

import dev.wallpaperhub.media.MediaProperties;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(S3Properties.class)
class S3Configuration {

    /**
     * Static credentials from the environment (the SDK's default provider chain would look at files and the metadata service of a cloud, none
     * of which exist here). Checksums only where the API requires them: since 2.30 the SDK adds CRC32 trailers to every upload, which older
     * S3-compatible servers refuse. The timeouts keep a dead storage from holding a request: the whole call may take 6 s, one attempt 3 s.
     */
    @Bean(destroyMethod = "close")
    S3Client s3Client(S3Properties properties) {
        return S3Client.builder()
                .endpointOverride(URI.create(properties.endpoint()))
                .region(Region.of(properties.region()))
                .forcePathStyle(properties.pathStyle())
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())))
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .overrideConfiguration(ClientOverrideConfiguration.builder()
                        .apiCallTimeout(Duration.ofSeconds(6))
                        .apiCallAttemptTimeout(Duration.ofSeconds(3))
                        .build())
                .build();
    }

    /**
     * Signs the URLs that leave the service. They must name the address a browser reaches the storage at ({@code localhost:9000}), not the
     * one of the Docker network ({@code s3:9000}): the host is part of the signature. That address is the scheme, host and port of
     * {@code S3_PUBLIC_BASE_URL}. Signing needs no network call.
     */
    @Bean(destroyMethod = "close")
    S3Presigner s3Presigner(S3Properties properties, MediaProperties media) {
        return S3Presigner.builder()
                .endpointOverride(publicEndpoint(media.publicBaseUrl()))
                .region(Region.of(properties.region()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())))
                .serviceConfiguration(software.amazon.awssdk.services.s3.S3Configuration.builder()
                        .pathStyleAccessEnabled(properties.pathStyle())
                        .build())
                .build();
    }

    /** {@code http://localhost:9000/wallpaperhub-media} is served by {@code http://localhost:9000}. */
    static URI publicEndpoint(String publicBaseUrl) {
        URI base = URI.create(publicBaseUrl);
        return URI.create(base.getScheme() + "://" + base.getAuthority());
    }

    @Bean
    ObjectStorage objectStorage(S3Client client, S3Presigner presigner, S3Properties properties) {
        return new S3ObjectStorage(client, presigner, properties);
    }

    @Bean
    S3Readiness s3Readiness(ObjectStorage storage) {
        return new S3Readiness(storage);
    }
}
