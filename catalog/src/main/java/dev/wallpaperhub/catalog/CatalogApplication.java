package dev.wallpaperhub.catalog;

import dev.wallpaperhub.platform.PlatformApplication;
import dev.wallpaperhub.platform.Startup;

@PlatformApplication
public class CatalogApplication {

    /** Required beside {@link Startup#COMMON_REQUIRED}. */
    private static final String[] REQUIRED = {
        "MONGO_URI",
        "MONGO_DATABASE",
        "OIDC_TOKEN_URI",
        "OIDC_CLIENT_SECRET",
        "MEDIA_BASE_URL",
        "ACCOUNT_GRPC_ADDR",
        "REDIS_HOST",
        "REDIS_PORT",
        "ELASTICSEARCH_URL"
    };

    public static void main(String[] args) {
        Startup.run(CatalogApplication.class, args, REQUIRED);
    }
}
