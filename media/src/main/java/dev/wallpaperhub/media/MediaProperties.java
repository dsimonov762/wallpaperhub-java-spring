package dev.wallpaperhub.media;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code media.*} in application.yml.
 *
 * @param publicBaseUrl {@code S3_PUBLIC_BASE_URL}: where the public bucket is served, bucket name included
 *     ({@code http://localhost:9000/wallpaperhub-media}); the URL of a variant is this, a slash and the variant's key
 */
@ConfigurationProperties("media")
public record MediaProperties(String publicBaseUrl) {

    public String urlOf(String key) {
        String base =
                publicBaseUrl.endsWith("/") ? publicBaseUrl.substring(0, publicBaseUrl.length() - 1) : publicBaseUrl;
        return base + "/" + key;
    }
}
