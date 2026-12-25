package dev.wallpaperhub.notification.account;

import dev.wallpaperhub.account.v1.AccountServiceGrpc;
import dev.wallpaperhub.account.v1.GetUserRequest;
import dev.wallpaperhub.account.v1.User;
import dev.wallpaperhub.platform.grpc.GrpcClientCall;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import dev.wallpaperhub.platform.security.ClientCredentials;

/**
 * The gRPC client to account-service (README 8), for {@code GetUser} only. The deadline, the retries, the circuit breaker and the
 * token of the service itself are {@link GrpcClientCall} of {@code platform}, the same as in catalog's client; this class maps the
 * messages of {@code contracts/proto/account}.
 */
public class GrpcUserDirectory implements UserDirectory {

    private final AccountServiceGrpc.AccountServiceBlockingStub stub;
    private final GrpcClientCall rpc;

    public GrpcUserDirectory(
            AccountServiceGrpc.AccountServiceBlockingStub stub,
            ClientCredentials credentials,
            CircuitBreaker breaker,
            AccountProperties properties) {
        this.stub = stub;
        this.rpc = new GrpcClientCall(
                "account", "user.not-found", credentials, breaker, properties.deadline(), properties.retries());
    }

    @Override
    public UserInfo find(String userId) {
        GetUserRequest request = GetUserRequest.newBuilder().setId(userId).build();
        User user = rpc.call(stub, s -> s.getUser(request));
        String name = user.getDisplayName().isBlank() ? user.getUsername() : user.getDisplayName();
        return new UserInfo(user.getId(), name, user.getEmail(), user.getLocale());
    }
}
