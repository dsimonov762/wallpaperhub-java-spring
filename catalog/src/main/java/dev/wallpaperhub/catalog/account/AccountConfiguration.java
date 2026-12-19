package dev.wallpaperhub.catalog.account;

import dev.wallpaperhub.account.v1.AccountServiceGrpc;
import dev.wallpaperhub.catalog.metrics.CatalogMetrics;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import dev.wallpaperhub.platform.security.ClientCredentials;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AccountProperties.class)
class AccountConfiguration {

    /** The connection is made at the first call, not at start: catalog starts while account is down. */
    @Bean(destroyMethod = "shutdown")
    ManagedChannel accountChannel(AccountProperties properties) {
        ManagedChannelBuilder<?> builder = ManagedChannelBuilder.forTarget(properties.grpcAddr());
        return builder.usePlaintext().build();
    }

    @Bean
    AuthorLookup authorLookup(
            ManagedChannel channel,
            ClientCredentials credentials,
            AccountProperties properties,
            CatalogMetrics metrics) {
        CircuitBreaker breaker =
                new CircuitBreaker(properties.breakerThreshold(), properties.breakerOpenFor(), System::nanoTime);
        metrics.watchBreaker("account", breaker::state);
        var stub = AccountServiceGrpc.newBlockingStub(channel);
        return new GrpcAuthorLookup(stub, credentials, breaker, properties);
    }
}
