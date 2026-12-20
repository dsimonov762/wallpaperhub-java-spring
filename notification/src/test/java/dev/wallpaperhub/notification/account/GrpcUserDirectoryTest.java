package dev.wallpaperhub.notification.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.account.v1.AccountServiceGrpc;
import dev.wallpaperhub.account.v1.GetUserRequest;
import dev.wallpaperhub.account.v1.User;
import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.TokenServer;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The lookup of a user against an AccountService in the same process, which answers what the test tells it to. */
@Timeout(30)
class GrpcUserDirectoryTest {

    private static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

    private final AtomicInteger calls = new AtomicInteger();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    /** What the next calls answer, one entry per call; the last one is repeated. */
    private final Deque<Status> answers = new ArrayDeque<>();

    private TokenServer tokens;
    private Server server;
    private ManagedChannel channel;

    @BeforeEach
    void start() throws IOException {
        tokens = new TokenServer();
        String name = "account-" + System.nanoTime();
        AccountServiceGrpc.AccountServiceImplBase service = new AccountServiceGrpc.AccountServiceImplBase() {
            @Override
            public void getUser(GetUserRequest request, StreamObserver<User> out) {
                calls.incrementAndGet();
                Status answer = answers.size() > 1 ? answers.poll() : answers.peek();
                if (answer == null || answer.isOk()) {
                    User user = User.newBuilder()
                            .setId(request.getId())
                            .setUsername("alice")
                            .setDisplayName("Alice A.")
                            .setEmail("alice@example.org")
                            .setLocale("de")
                            .build();
                    out.onNext(user);
                    out.onCompleted();
                } else {
                    out.onError(answer.asRuntimeException());
                }
            }
        };
        ServerInterceptor capture = new ServerInterceptor() {
            @Override
            public <Q, R> ServerCall.Listener<Q> interceptCall(
                    ServerCall<Q, R> call, Metadata headers, ServerCallHandler<Q, R> next) {
                authorizations.add(headers.get(AUTHORIZATION));
                return next.startCall(call, headers);
            }
        };
        server = InProcessServerBuilder.forName(name)
                .directExecutor()
                .addService(ServerInterceptors.intercept(service, capture))
                .build()
                .start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
    }

    @AfterEach
    void stop() {
        channel.shutdownNow();
        server.shutdownNow();
        tokens.close();
    }

    private GrpcUserDirectory directory() {
        Duration open = Duration.ofSeconds(10);
        AccountProperties properties = new AccountProperties("unused:9090", Duration.ofSeconds(1), 2, 3, open);
        CircuitBreaker breaker = new CircuitBreaker(3, open, System::nanoTime);
        var stub = AccountServiceGrpc.newBlockingStub(channel);
        return new GrpcUserDirectory(stub, tokens.credentials(), breaker, properties);
    }

    @Test
    void readsTheUserAndSendsTheTokenOfTheService() {
        answers.add(Status.OK);

        UserInfo user = directory().find(Fixtures.ALICE);

        assertThat(user).isEqualTo(new UserInfo(Fixtures.ALICE, "Alice A.", "alice@example.org", "de"));
        assertThat(authorizations).containsExactly("Bearer t1");
    }

    @Test
    void anUnknownUserIsA404() {
        answers.add(Status.NOT_FOUND);

        Throwable failure = catchThrowable(() -> directory().find(Fixtures.ALICE));

        assertThat(Fixtures.status(failure)).isEqualTo(404);
        assertThat(Fixtures.code(failure)).isEqualTo("user.not-found");
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void aMomentOfTroubleIsRetried() {
        answers.add(Status.UNAVAILABLE);
        answers.add(Status.UNAVAILABLE);
        answers.add(Status.OK);

        UserInfo user = directory().find(Fixtures.ALICE);

        assertThat(user.displayName()).isEqualTo("Alice A.");
        assertThat(calls.get()).isEqualTo(3);
    }

    @Test
    void troubleThatLastsIsAnUnavailableAccountAfterTheRetries() {
        answers.add(Status.UNAVAILABLE);

        Throwable failure = catchThrowable(() -> directory().find(Fixtures.ALICE));

        assertThat(failure).isInstanceOf(AppException.class);
        assertThat(Fixtures.status(failure)).isEqualTo(503);
        assertThat(calls.get()).isEqualTo(3);
    }

    @Test
    void aRefusedTokenIsNotRetried() {
        answers.add(Status.UNAUTHENTICATED);

        Throwable failure = catchThrowable(() -> directory().find(Fixtures.ALICE));

        assertThat(Fixtures.status(failure)).isEqualTo(503);
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void aBreakerThatIsOpenAnswersWithoutCalling() {
        answers.add(Status.UNAVAILABLE);
        GrpcUserDirectory directory = directory();
        for (int i = 0; i < 3; i++) {
            Throwable failure = catchThrowable(() -> directory.find(Fixtures.ALICE));
            assertThat(failure).isInstanceOf(AppException.class);
        }
        int before = calls.get();

        Throwable failure = catchThrowable(() -> directory.find(Fixtures.ALICE));

        assertThat(Fixtures.status(failure)).isEqualTo(503);
        assertThat(calls.get()).isEqualTo(before);
    }
}
