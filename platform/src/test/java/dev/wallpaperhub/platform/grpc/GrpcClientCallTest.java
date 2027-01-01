package dev.wallpaperhub.platform.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import dev.wallpaperhub.platform.security.ClientCredentials;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.AbstractStub;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.ServerCalls;
import io.grpc.stub.StreamObserver;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * {@link GrpcClientCall} against a service in the same process that answers what the test tells it to. The stub and the method are written by
 * hand (strings on the wire), because the generated ones belong to the modules that call.
 */
@Timeout(30)
class GrpcClientCallTest {

    private static final String TOKEN = "s3cr3t-service-token";
    private static final String HANG = "hang";
    private static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    private static final MethodDescriptor<String, String> SAY = MethodDescriptor.<String, String>newBuilder()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName(MethodDescriptor.generateFullMethodName("test.Echo", "Say"))
            .setRequestMarshaller(new Utf8())
            .setResponseMarshaller(new Utf8())
            .build();

    private final AtomicInteger calls = new AtomicInteger();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    /** What the next calls answer, one entry per call; the last one repeats. An empty list answers OK. */
    private final ConcurrentLinkedDeque<Status> answers = new ConcurrentLinkedDeque<>();

    private final ClientCredentials credentials = mock(ClientCredentials.class);
    /** Opens after one failure, so that a test sees at once whether a call counted as one. */
    private final CircuitBreaker breaker = new CircuitBreaker(1, Duration.ofMinutes(1), System::nanoTime);

    private Server server;
    private ManagedChannel channel;
    private EchoStub stub;

    @BeforeEach
    void start() throws IOException {
        when(credentials.token()).thenReturn(TOKEN);
        String name = "echo-" + System.nanoTime();
        ServerServiceDefinition service = ServerServiceDefinition.builder("test.Echo")
                .addMethod(SAY, ServerCalls.asyncUnaryCall(this::handle))
                .build();
        server = InProcessServerBuilder.forName(name)
                .directExecutor()
                .addService(ServerInterceptors.intercept(service, recordAuthorization()))
                .build()
                .start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        stub = new EchoStub(channel, CallOptions.DEFAULT);
    }

    @AfterEach
    void stop() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    @Test
    void sendsTheTokenOfTheServiceAndReturnsTheAnswer() {
        String answer = caller(Duration.ofSeconds(5), 2).call(stub, s -> s.say("hi"));

        assertThat(answer).isEqualTo("echo:hi");
        assertThat(authorizations).containsExactly("Bearer " + TOKEN);
        assertThat(calls).hasValue(1);
        assertThat(breaker.isOpen()).isFalse();
    }

    @Test
    void triesAgainAfterUnavailableAndSucceeds() {
        answers.add(Status.UNAVAILABLE);
        answers.add(Status.UNAVAILABLE);
        answers.add(Status.OK);

        String answer = caller(Duration.ofSeconds(5), 2).call(stub, s -> s.say("hi"));

        assertThat(answer).isEqualTo("echo:hi");
        assertThat(calls).hasValue(3);
        assertThat(breaker.isOpen()).isFalse();
    }

    @Test
    void givesUpAfterTheRetriesNamesTheDependencyAndCountsOneFailure() {
        answers.add(Status.UNAVAILABLE.withDescription("detail of the other side"));

        AppException e = failingCall(Duration.ofSeconds(5), 2);
        assertThat(e.status()).isEqualTo(503);
        assertThat(e.code()).isEqualTo("upstream.unavailable");
        assertThat(e.args()).containsEntry("service", "account");
        assertThat(e.toString()).doesNotContain(TOKEN).doesNotContain("detail of the other side");

        assertThat(calls).hasValue(3); // the first attempt and two retries
        assertThat(breaker.isOpen()).isTrue(); // one failure of the whole call, not one per attempt
    }

    @Test
    void aCallCountsOnceForTheBreakerNotOncePerAttempt() {
        answers.add(Status.UNAVAILABLE);
        CircuitBreaker opensAfterTwo = new CircuitBreaker(2, Duration.ofMinutes(1), System::nanoTime);
        GrpcClientCall caller =
                new GrpcClientCall("account", "user.not-found", credentials, opensAfterTwo, Duration.ofSeconds(5), 2);

        assertThatThrownBy(() -> caller.call(stub, s -> s.say("hi"))).isInstanceOf(AppException.class);
        assertThat(calls).hasValue(3);
        assertThat(opensAfterTwo.isOpen()).isFalse(); // three attempts, one failure

        assertThatThrownBy(() -> caller.call(stub, s -> s.say("hi"))).isInstanceOf(AppException.class);
        assertThat(opensAfterTwo.isOpen()).isTrue();
    }

    @Test
    void triesAgainWhenTheDeadlineIsExceeded() {
        answers.add(Status.UNKNOWN.withDescription(HANG));

        assertThat(failingCall(Duration.ofMillis(150), 1).status()).isEqualTo(503);

        assertThat(calls).hasValue(2);
        assertThat(breaker.isOpen()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(
            value = Status.Code.class,
            names = {"INTERNAL", "PERMISSION_DENIED", "INVALID_ARGUMENT", "FAILED_PRECONDITION"})
    void doesNotTryAgainWhatIsNotAMomentsTrouble(Status.Code code) {
        answers.add(code.toStatus());

        assertThat(failingCall(Duration.ofSeconds(5), 2).status()).isEqualTo(503);

        assertThat(calls).hasValue(1);
        assertThat(breaker.isOpen()).isTrue();
    }

    @Test
    void notFoundBecomesA404WithTheGivenCodeAndIsNotAFailureOfTheDependency() {
        answers.add(Status.NOT_FOUND);

        AppException e = failingCall(Duration.ofSeconds(5), 2);
        assertThat(e.status()).isEqualTo(404);
        assertThat(e.code()).isEqualTo("user.not-found");

        assertThat(calls).hasValue(1);
        assertThat(breaker.isOpen()).isFalse();
    }

    @Test
    void aRejectedTokenIsForgottenSoTheNextCallAsksForANewOne() {
        answers.add(Status.UNAUTHENTICATED);

        assertThat(failingCall(Duration.ofSeconds(5), 2).status()).isEqualTo(503);

        verify(credentials).invalidate();
        assertThat(calls).hasValue(1);
    }

    @Test
    void otherFailuresLeaveTheTokenAlone() {
        answers.add(Status.UNAVAILABLE);

        failingCall(Duration.ofSeconds(5), 0);

        verify(credentials, never()).invalidate();
    }

    @Test
    void anOpenBreakerAnswers503WithoutCallingTheService() {
        breaker.failure();

        AppException e = failingCall(Duration.ofSeconds(5), 2);
        assertThat(e.status()).isEqualTo(503);
        assertThat(e.args()).containsEntry("service", "account");

        assertThat(calls).hasValue(0);
    }

    @Test
    void aFailureToGetTheTokenIsReportedAsItIsAndNothingIsCalled() {
        AppException tokenFailure = AppException.dependencyDown("keycloak");
        when(credentials.token()).thenThrow(tokenFailure);

        assertThatThrownBy(() -> caller(Duration.ofSeconds(5), 2).call(stub, s -> s.say("hi")))
                .isSameAs(tokenFailure);

        assertThat(calls).hasValue(0);
        assertThat(breaker.isOpen()).isFalse();
    }

    /** Runs a call that must fail with a problem and returns it. */
    private AppException failingCall(Duration deadline, int retries) {
        Throwable thrown = catchThrowable(() -> caller(deadline, retries).call(stub, s -> s.say("hi")));
        assertThat(thrown).isInstanceOf(AppException.class);
        return (AppException) thrown;
    }

    private GrpcClientCall caller(Duration deadline, int retries) {
        return new GrpcClientCall("account", "user.not-found", credentials, breaker, deadline, retries);
    }

    private void handle(String request, StreamObserver<String> out) {
        calls.incrementAndGet();
        Status answer = answers.size() > 1 ? answers.poll() : answers.peek();
        if (answer == null || answer.isOk()) {
            out.onNext("echo:" + request);
            out.onCompleted();
        } else if (!HANG.equals(answer.getDescription())) {
            out.onError(answer.asRuntimeException());
        }
        // HANG: no answer at all, the client's deadline ends the call
    }

    private ServerInterceptor recordAuthorization() {
        return new ServerInterceptor() {
            @Override
            public <Q, P> ServerCall.Listener<Q> interceptCall(
                    ServerCall<Q, P> call, Metadata headers, ServerCallHandler<Q, P> next) {
                authorizations.add(headers.get(AUTHORIZATION));
                return next.startCall(call, headers);
            }
        };
    }

    /** A client stub of the one method, the way the generated ones look. */
    private static final class EchoStub extends AbstractStub<EchoStub> {

        EchoStub(Channel channel, CallOptions options) {
            super(channel, options);
        }

        @Override
        protected EchoStub build(Channel channel, CallOptions options) {
            return new EchoStub(channel, options);
        }

        String say(String request) {
            return ClientCalls.blockingUnaryCall(getChannel(), SAY, getCallOptions(), request);
        }
    }

    private static final class Utf8 implements MethodDescriptor.Marshaller<String> {

        @Override
        public InputStream stream(String value) {
            return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public String parse(InputStream stream) {
            try {
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
