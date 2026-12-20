package dev.wallpaperhub.notification;

import dev.wallpaperhub.platform.PlatformApplication;
import dev.wallpaperhub.platform.Startup;

@PlatformApplication
public class NotificationApplication {

    /** Required beside {@link Startup#COMMON_REQUIRED}. */
    private static final String[] REQUIRED = {
        "REDIS_HOST", "REDIS_PORT", "OIDC_TOKEN_URI", "OIDC_CLIENT_SECRET", "ACCOUNT_GRPC_ADDR"
    };

    public static void main(String[] args) {
        Startup.run(NotificationApplication.class, args, REQUIRED);
    }
}
