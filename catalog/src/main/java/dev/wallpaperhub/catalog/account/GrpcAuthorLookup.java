package dev.wallpaperhub.catalog.account;

import dev.wallpaperhub.account.v1.AccountServiceGrpc;
import dev.wallpaperhub.account.v1.GetUserRequest;
import dev.wallpaperhub.account.v1.GetUsersByIdsRequest;
import dev.wallpaperhub.account.v1.GetUsersByIdsResponse;
import dev.wallpaperhub.account.v1.User;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import dev.wallpaperhub.platform.security.ClientCredentials;
import io.grpc.ClientInterceptor;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The gRPC client to account-service (README 8): a deadline per call, a few retries for what may be a moment's trouble, a
 * circuit breaker, and the token of the service itself in the {@code authorization} metadata (the server requires the
 * {@code internal} role). The token never appears in a log line or an exception message.
 */
public class GrpcAuthorLookup implements AuthorLookup {

    /** The most ids that one {@code GetUsersByIds} takes (contracts/proto/account). */
    static final int MAX_IDS = 100;

    private static final Logger LOG = LoggerFactory.getLogger(GrpcAuthorLookup.class);
    private static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

    private final AccountServiceGrpc.AccountServiceBlockingStub stub;
    private final ClientCredentials credentials;
    private final CircuitBreaker breaker;
    private final AccountProperties properties;

    public GrpcAuthorLookup(
            AccountServiceGrpc.AccountServiceBlockingStub stub,
            ClientCredentials credentials,
            CircuitBreaker breaker,
            AccountProperties properties) {
        this.stub = stub;
        this.credentials = credentials;
        this.breaker = breaker;
        this.properties = properties;
    }

    @Override
    public Author find(String userId) {
        GetUserRequest request = GetUserRequest.newBuilder().setId(userId).build();
        return call(stub -> author(stub.getUser(request)));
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
            GetUsersByIdsResponse response = call(stub -> stub.getUsersByIds(request));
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

    /**
     * One call with the deadline, the retries and the breaker: a moment's trouble ({@code UNAVAILABLE}, {@code DEADLINE_EXCEEDED}) is
     * tried again, anything else is not.
     */
    private <R> R call(Function<AccountServiceGrpc.AccountServiceBlockingStub, R> rpc) {
        String token = credentials.token();
        if (!breaker.allow()) {
            throw AppException.dependencyDown("account");
        }
        Metadata headers = new Metadata();
        headers.put(AUTHORIZATION, "Bearer " + token);
        ClientInterceptor attach = MetadataUtils.newAttachHeadersInterceptor(headers);
        long deadlineMillis = properties.deadline().toMillis();
        StatusRuntimeException last = null;
        for (int attempt = 0; attempt <= properties.retries(); attempt++) {
            try {
                var timed = stub.withDeadlineAfter(deadlineMillis, TimeUnit.MILLISECONDS);
                R result = rpc.apply(timed.withInterceptors(attach));
                breaker.success();
                return result;
            } catch (StatusRuntimeException e) {
                last = e;
                Status.Code code = e.getStatus().getCode();
                if (code == Status.Code.NOT_FOUND) {
                    breaker.success();
                    throw AppException.notFound("user.not-found");
                }
                if (code != Status.Code.UNAVAILABLE && code != Status.Code.DEADLINE_EXCEEDED) {
                    break;
                }
            }
        }
        if (last != null && last.getStatus().getCode() == Status.Code.UNAUTHENTICATED) {
            credentials.invalidate();
        }
        breaker.failure();
        String why = last == null ? "unknown" : last.getStatus().getCode().name();
        LOG.warn("account-service did not answer a user lookup: {}", why);
        throw AppException.dependencyDown("account");
    }
}
