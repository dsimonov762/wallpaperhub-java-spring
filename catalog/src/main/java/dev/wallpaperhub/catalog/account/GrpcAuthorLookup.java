package dev.wallpaperhub.catalog.account;

import dev.wallpaperhub.account.v1.AccountServiceGrpc;
import dev.wallpaperhub.account.v1.GetUserRequest;
import dev.wallpaperhub.account.v1.User;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import dev.wallpaperhub.platform.security.ClientCredentials;
import io.grpc.ClientInterceptor;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The gRPC client to account-service (README 8): a deadline per call, a few retries for what may be a moment's trouble, a
 * circuit breaker, and the token of the service itself in the {@code authorization} metadata (the server requires the
 * {@code internal} role). The token never appears in a log line or an exception message.
 */
public class GrpcAuthorLookup implements AuthorLookup {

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
        String token = credentials.token();
        if (!breaker.allow()) {
            throw AppException.dependencyDown("account");
        }
        Metadata headers = new Metadata();
        headers.put(AUTHORIZATION, "Bearer " + token);
        ClientInterceptor attach = MetadataUtils.newAttachHeadersInterceptor(headers);
        GetUserRequest request = GetUserRequest.newBuilder().setId(userId).build();
        long deadlineMillis = properties.deadline().toMillis();
        StatusRuntimeException last = null;
        for (int attempt = 0; attempt <= properties.retries(); attempt++) {
            try {
                var timed = stub.withDeadlineAfter(deadlineMillis, TimeUnit.MILLISECONDS);
                User user = timed.withInterceptors(attach).getUser(request);
                breaker.success();
                String avatar = user.getAvatarUrl().isEmpty() ? null : user.getAvatarUrl();
                return new Author(user.getId(), user.getUsername(), user.getDisplayName(), avatar);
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
