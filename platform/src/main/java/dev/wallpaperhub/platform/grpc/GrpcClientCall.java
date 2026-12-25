package dev.wallpaperhub.platform.grpc;

import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import dev.wallpaperhub.platform.security.ClientCredentials;
import io.grpc.ClientInterceptor;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.AbstractStub;
import io.grpc.stub.MetadataUtils;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One call of a gRPC client to another service (README 8): a deadline per attempt, a few retries for what may be a moment's trouble
 * ({@code UNAVAILABLE}, {@code DEADLINE_EXCEEDED}; anything else is not tried again), a circuit breaker, and the token of the service
 * itself in the {@code authorization} metadata (the server requires the {@code internal} role). {@code NOT_FOUND} becomes a 404
 * with the given problem code; every other failure is a {@code 503} naming the dependency. The token never appears in a log line or
 * an exception message.
 *
 * <p>The generated stubs belong to the module that calls (each module generates the ones it needs from {@code contracts/proto}),
 * so this class is generic in the stub: the module hands over the stub and the call.
 */
public final class GrpcClientCall {

    private static final Logger LOG = LoggerFactory.getLogger(GrpcClientCall.class);
    private static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

    private final String dependency;
    private final String notFoundCode;
    private final ClientCredentials credentials;
    private final CircuitBreaker breaker;
    private final Duration deadline;
    private final int retries;

    /**
     * One client of one service.
     *
     * @param dependency the name of the service that is called, as it appears in the {@code 503} problem and in the log ({@code account})
     * @param notFoundCode the problem code of the {@code 404} that {@code NOT_FOUND} becomes ({@code user.not-found})
     * @param retries how often a call that failed with UNAVAILABLE or DEADLINE_EXCEEDED is tried again
     */
    public GrpcClientCall(
            String dependency,
            String notFoundCode,
            ClientCredentials credentials,
            CircuitBreaker breaker,
            Duration deadline,
            int retries) {
        this.dependency = dependency;
        this.notFoundCode = notFoundCode;
        this.credentials = credentials;
        this.breaker = breaker;
        this.deadline = deadline;
        this.retries = retries;
    }

    /** Runs {@code rpc} on the stub with the deadline, the retries and the breaker. */
    public <S extends AbstractStub<S>, R> R call(S stub, Function<S, R> rpc) {
        String token = credentials.token();
        if (!breaker.allow()) {
            throw AppException.dependencyDown(dependency);
        }
        Metadata headers = new Metadata();
        headers.put(AUTHORIZATION, "Bearer " + token);
        ClientInterceptor attach = MetadataUtils.newAttachHeadersInterceptor(headers);
        long deadlineMillis = deadline.toMillis();
        StatusRuntimeException last = null;
        for (int attempt = 0; attempt <= retries; attempt++) {
            try {
                S timed = stub.withDeadlineAfter(deadlineMillis, TimeUnit.MILLISECONDS);
                R result = rpc.apply(timed.withInterceptors(attach));
                breaker.success();
                return result;
            } catch (StatusRuntimeException e) {
                last = e;
                Status.Code code = e.getStatus().getCode();
                if (code == Status.Code.NOT_FOUND) {
                    breaker.success();
                    throw AppException.notFound(notFoundCode);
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
        LOG.warn("{}-service did not answer a call: {}", dependency, why);
        throw AppException.dependencyDown(dependency);
    }
}
