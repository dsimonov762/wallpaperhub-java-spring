package dev.wallpaperhub.catalog.account;

import dev.wallpaperhub.account.v1.AccountServiceGrpc;
import dev.wallpaperhub.account.v1.GetUserRequest;
import dev.wallpaperhub.account.v1.GetUsersByIdsRequest;
import dev.wallpaperhub.account.v1.GetUsersByIdsResponse;
import dev.wallpaperhub.account.v1.User;
import dev.wallpaperhub.platform.grpc.GrpcClientCall;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import dev.wallpaperhub.platform.security.ClientCredentials;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * The gRPC client to account-service (README 8). The deadline, the retries, the circuit breaker and the token of the service itself
 * are {@link GrpcClientCall} of {@code platform}; this class maps the messages of {@code contracts/proto/account}.
 */
public class GrpcAuthorLookup implements AuthorLookup {

    /** The most ids that one {@code GetUsersByIds} takes (contracts/proto/account). */
    static final int MAX_IDS = 100;

    private final AccountServiceGrpc.AccountServiceBlockingStub stub;
    private final GrpcClientCall rpc;

    public GrpcAuthorLookup(
            AccountServiceGrpc.AccountServiceBlockingStub stub,
            ClientCredentials credentials,
            CircuitBreaker breaker,
            AccountProperties properties) {
        this.stub = stub;
        this.rpc = new GrpcClientCall(
                "account", "user.not-found", credentials, breaker, properties.deadline(), properties.retries());
    }

    @Override
    public Author find(String userId) {
        GetUserRequest request = GetUserRequest.newBuilder().setId(userId).build();
        return rpc.call(stub, s -> author(s.getUser(request)));
    }

    /** One call per {@value #MAX_IDS} users (the limit of {@code GetUsersByIds}); a user that account does not know is not in the map. */
    @Override
    public Map<String, Author> findAll(Collection<String> userIds) {
        List<String> ids = List.copyOf(new LinkedHashSet<>(userIds));
        Map<String, Author> found = new LinkedHashMap<>();
        for (int from = 0; from < ids.size(); from += MAX_IDS) {
            List<String> chunk = ids.subList(from, Math.min(from + MAX_IDS, ids.size()));
            GetUsersByIdsRequest request =
                    GetUsersByIdsRequest.newBuilder().addAllIds(chunk).build();
            GetUsersByIdsResponse response = rpc.call(stub, s -> s.getUsersByIds(request));
            for (User user : response.getUsersList()) {
                found.put(user.getId(), author(user));
            }
        }
        return found;
    }

    private static Author author(User user) {
        String avatar = user.getAvatarUrl().isEmpty() ? null : user.getAvatarUrl();
        return new Author(user.getId(), user.getUsername(), user.getDisplayName(), avatar);
    }
}
