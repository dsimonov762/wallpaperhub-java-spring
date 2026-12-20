package dev.wallpaperhub.notification.account;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code notification.account.*} in application.yml; {@code grpcAddr} is {@code ACCOUNT_GRPC_ADDR} ({@code host:port}), and README
 * section 8 gives the rest: 300 ms deadline, 2 retries, a circuit breaker.
 *
 * @param retries how often a call that failed with UNAVAILABLE or DEADLINE_EXCEEDED is tried again
 */
@ConfigurationProperties("notification.account")
public record AccountProperties(
        String grpcAddr,
        @DefaultValue("300ms") Duration deadline,
        @DefaultValue("2") int retries,
        @DefaultValue("5") int breakerThreshold,
        @DefaultValue("10s") Duration breakerOpenFor) {}
