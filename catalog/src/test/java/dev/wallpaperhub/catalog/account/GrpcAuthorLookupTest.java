package dev.wallpaperhub.catalog.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.wallpaperhub.account.v1.AccountServiceGrpc;
import dev.wallpaperhub.account.v1.GetUserRequest;
import dev.wallpaperhub.account.v1.GetUsersByIdsRequest;
import dev.wallpaperhub.account.v1.GetUsersByIdsResponse;
import dev.wallpaperhub.account.v1.User;
import dev.wallpaperhub.catalog.TokenServer;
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
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The lookup of an author against an AccountService in the same process, which answers what the test tells it to. */
@Timeout(30)
class GrpcAuthorLookupTest {

    private static final String USER = "00000000-0000-4000-8000-000000000001";
    private static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

    private final AtomicInteger calls = new AtomicInteger();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    /** What the next calls answer, one entry per call; the last one is repeated. */
    private final Deque<Status> answers = new ArrayDeque<>();

    private TokenServer tokens;
    private Server server;
    private ManagedChannel channel;
    private volatile String avatar = "";
    /** The ids of every {@code GetUsersByIds} call, in order. */
    private final List<List<String>> batches = new CopyOnWriteArrayList<>();
    /** The users that account does not know: they are left out of the answer of {@code GetUsersByIds}. */
    private volatile Set<String> unknown = Set.of();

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
                            .setAvatarUrl(avatar)
                            .build();
                    out.onNext(user);
                    out.onCompleted();
                } else {
                    out.onError(answer.asRuntimeException());
                }
            }

            @Override
            public void getUsersByIds(GetUsersByIdsRequest request, StreamObserver<GetUsersByIdsResponse> out) {
                calls.incrementAndGet();
                batches.add(request.getIdsList());
                Status answer = answers.size() > 1 ? answers.poll() : answers.peek();
                if (answer == null || answer.isOk()) {
                    GetUsersByIdsResponse.Builder response = GetUsersByIdsResponse.newBuilder();
                    for (String id : request.getIdsList()) {
                        if (!unknown.contains(id)) {
                            response.addUsers(User.newBuilder()
                                    .setId(id)
                                    .setUsername("user-" + id.substring(id.length() - 4))
                                    .setDisplayName("User " + id.substring(id.length() - 4))
                                    .setAvatarUrl(avatar));
                        }
                    }
                    out.onNext(response.build());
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

    private GrpcAuthorLookup lookup() {
        Duration open = Duration.ofSeconds(10);
        AccountProperties properties = new AccountProperties("unused:9090", Duration.ofSeconds(1), 2, 3, open);
        CircuitBreaker breaker = new CircuitBreaker(3, open, System::nanoTime);
        var stub = AccountServiceGrpc.newBlockingStub(channel);
        return new GrpcAuthorLookup(stub, tokens.credentials(), breaker, properties);
    }

    @Test
    void readsTheAuthorAndSendsTheTokenOfTheService() {
        answers.add(Status.OK);

        Author author = lookup().find(USER);

        assertThat(author).isEqualTo(new Author(USER, "alice", "Alice A.", null));
        assertThat(authorizations).containsExactly("Bearer t1");
    }

    @Test
    void anAvatarThatIsThereIsKept() {
        answers.add(Status.OK);
        avatar = "http://localhost:9000/avatars/a.webp";

        Author author = lookup().find(USER);

        assertThat(author.avatarUrl()).isEqualTo("http://localhost:9000/avatars/a.webp");
    }

    @Test
    void anUnknownUserIsA404() {
        answers.add(Status.NOT_FOUND);

        Throwable failure = catchThrowable(() -> lookup().find(USER));

        AppException problem = (AppException) failure;
        assertThat(problem.status()).isEqualTo(404);
        assertThat(problem.code()).isEqualTo("user.not-found");
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void aMomentOfTroubleIsRetried() {
        answers.add(Status.UNAVAILABLE);
        answers.add(Status.UNAVAILABLE);
        answers.add(Status.OK);

        Author author = lookup().find(USER);

        assertThat(author.username()).isEqualTo("alice");
        assertThat(calls.get()).isEqualTo(3);
    }

    @Test
    void troubleThatLastsIsAnUnavailableAccountAfterTheRetries() {
        answers.add(Status.UNAVAILABLE);

        Throwable failure = catchThrowable(() -> lookup().find(USER));

        assertThat(((AppException) failure).status()).isEqualTo(503);
        assertThat(calls.get()).isEqualTo(3);
    }

    @Test
    void aRefusedTokenIsNotRetriedAndMakesTheNextCallFetchANewOne() {
        answers.add(Status.UNAUTHENTICATED);
        GrpcAuthorLookup lookup = lookup();

        Throwable failure = catchThrowable(() -> lookup.find(USER));
        var _ = catchThrowable(() -> lookup.find(USER));

        assertThat(((AppException) failure).status()).isEqualTo(503);
        assertThat(calls.get()).isEqualTo(2);
        assertThat(tokens.calls()).isEqualTo(2);
    }

    @Test
    void theBreakerOpensAfterTheThresholdAndAsksNoMore() {
        answers.add(Status.INTERNAL);
        GrpcAuthorLookup lookup = lookup();
        for (int i = 0; i < 3; i++) {
            var _ = catchThrowable(() -> lookup.find(USER));
        }

        Throwable refused = catchThrowable(() -> lookup.find(USER));

        assertThat(((AppException) refused).status()).isEqualTo(503);
        assertThat(calls.get()).isEqualTo(3);
    }

    private static String user(int n) {
        return String.format("00000000-0000-4000-8000-%012d", n);
    }

    @Test
    void severalAuthorsAreOneCallAndOnlyTheKnownOnesAreInTheAnswer() {
        answers.add(Status.OK);
        unknown = Set.of(user(2));

        Map<String, Author> found = lookup().findAll(List.of(user(1), user(2), user(3), user(1)));

        assertThat(found).containsOnlyKeys(user(1), user(3));
        assertThat(found.get(user(1)).username()).isEqualTo("user-0001");
        assertThat(found.get(user(1)).avatarUrl()).isNull();
        assertThat(batches).containsExactly(List.of(user(1), user(2), user(3)));
        assertThat(authorizations).containsExactly("Bearer t1");
    }

    @Test
    void moreThanOneHundredAuthorsAreAskedInChunksOfOneHundred() {
        answers.add(Status.OK);
        List<String> ids = new ArrayList<>();
        for (int n = 1; n <= 250; n++) {
            ids.add(user(n));
        }

        Map<String, Author> found = lookup().findAll(ids);

        assertThat(found).hasSize(250);
        assertThat(batches).extracting(List::size).containsExactly(100, 100, 50);
    }

    @Test
    void noAuthorsAreNoCall() {
        Map<String, Author> found = lookup().findAll(List.of());

        assertThat(found).isEmpty();
        assertThat(calls.get()).isZero();
    }

    @Test
    void aBatchIsRetriedLikeASingleLookupAndThenAnUnavailableAccount() {
        answers.add(Status.UNAVAILABLE);
        answers.add(Status.OK);
        Map<String, Author> found = lookup().findAll(List.of(user(1)));
        assertThat(found).hasSize(1);
        assertThat(calls.get()).isEqualTo(2);

        answers.clear();
        answers.add(Status.UNAVAILABLE);
        calls.set(0);
        Throwable failure = catchThrowable(() -> lookup().findAll(List.of(user(1))));

        assertThat(((AppException) failure).status()).isEqualTo(503);
        assertThat(calls.get()).isEqualTo(3);
    }
}
