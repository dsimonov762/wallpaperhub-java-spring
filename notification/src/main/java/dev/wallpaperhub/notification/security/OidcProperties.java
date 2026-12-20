package dev.wallpaperhub.notification.security;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code notification.oidc.*}: the identity of the service itself for calls to account ({@code OIDC_TOKEN_URI}, {@code OIDC_CLIENT_ID},
 * {@code OIDC_CLIENT_SECRET}); the secret comes from the environment and is never logged.
 */
@ConfigurationProperties("notification.oidc")
public record OidcProperties(
        String tokenUri,
        String clientId,
        String clientSecret,
        @DefaultValue("2s") Duration timeout,
        @DefaultValue("5") int breakerThreshold,
        @DefaultValue("10s") Duration breakerOpenFor) {}
