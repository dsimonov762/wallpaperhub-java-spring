package dev.wallpaperhub.media;

import dev.wallpaperhub.platform.PlatformApplication;
import dev.wallpaperhub.platform.Startup;

@PlatformApplication
public class MediaApplication {

    /** Required beside {@link Startup#COMMON_REQUIRED}. WP-S2 adds KAFKA_* when the code starts to use it. */
    private static final String[] REQUIRED = {
        "DB_HOST",
        "DB_PORT",
        "DB_NAME",
        "DB_USER",
        "DB_PASSWORD",
        "REDIS_HOST",
        "REDIS_PORT",
        "S3_ENDPOINT",
        "S3_ACCESS_KEY",
        "S3_SECRET_KEY",
        "S3_BUCKET_ORIGINALS",
        "S3_BUCKET_PUBLIC",
        "S3_PUBLIC_BASE_URL"
    };

    public static void main(String[] args) {
        Startup.run(MediaApplication.class, args, REQUIRED);
    }
}
