package dev.wallpaperhub.catalog.account;

import dev.wallpaperhub.account.v1.AccountServiceGrpc;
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

    /** The connection is made at the first call, not at start: catalog starts, and answers reads, while account is down. */
    @Bean(destroyMethod = "shutdown")
    ManagedChannel accountChannel(AccountProperties properties) {
        return ManagedChannelBuilder.forTarget(properties.grpcAddr()).usePlaintext().build();
    }

    @Bean
    AuthorLookup authorLookup(ManagedChannel channel, ClientCredentials credentials, AccountProperties properties) {
        CircuitBreaker breaker =
                new CircuitBreaker(properties.breakerThreshold(), properties.breakerOpenFor(), System::nanoTime);
        var stub = AccountServiceGrpc.newBlockingStub(channel);
        return new GrpcAuthorLookup(stub, credentials, breaker, properties);
    }
}
