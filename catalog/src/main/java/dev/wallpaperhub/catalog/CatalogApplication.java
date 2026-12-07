package dev.wallpaperhub.catalog;

import dev.wallpaperhub.platform.PlatformApplication;
import dev.wallpaperhub.platform.Startup;

@PlatformApplication
public class CatalogApplication {

    /** Required beside {@link Startup#COMMON_REQUIRED}. Later increments add REDIS_*, ELASTICSEARCH_URL, KAFKA_*, ACCOUNT_GRPC_ADDR and MEDIA_BASE_URL when the code starts to use them. */
    private static final String[] REQUIRED = {"MONGO_URI", "MONGO_DATABASE"};

    public static void main(String[] args) {
        Startup.run(CatalogApplication.class, args, REQUIRED);
    }
}
