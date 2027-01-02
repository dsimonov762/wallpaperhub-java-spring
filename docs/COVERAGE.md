# Test coverage

JaCoCo measures which lines the **unit tests** run (`./mvnw verify`); the numbers come with every CI run, and `verify` fails when a module falls below its minimum.

## Where to look

- **In CI:** the job `build and unit tests` ends with a table in its summary (lines and branches per module, plus the least covered classes), and uploads the HTML reports as the artifact `coverage`.
- **Locally:** `./mvnw verify`, then open `<module>/target/site/jacoco/index.html`. `scripts/coverage-summary.py` prints the same table from those reports. `-Djacoco.skip=true` switches the agent off.

## The minimum, and how it moves

Each module sets `coverage.minimum` in its own POM: the share of covered lines that `verify` accepts. The value is what the tests reached on the first run (1 Jan 2027) minus two points, so an ordinary change does not trip it. It **only goes up**: when a module's number has risen, the pull request that raised it also raises the minimum. Lowering one needs a sentence in the pull request that says why.

| Module | Lines on 1 Jan 2027 | Minimum |
|---|---|---|
| account | 89.8 % (80.7 % before WP-Q5 and Q8) | 87 % (78 % before) |
| catalog | 89.4 % | 87 % |
| media | 91.5 % | 89 % |
| notification | 87.9 % | 85 % |
| platform | 86.6 % (58.8 % before WP-Q2 to Q7) | 84 % (56 % before) |

The classes that protoc generates from `contracts/proto` (package `dev.wallpaperhub.account.v1`, about 1,200 lines in each of account, catalog and notification) are left out: the first measurement with them counted 51 / 59 / 51 % for account, catalog and notification, which said more about the generator than about the tests.

## What the number means, and does not

- It counts what **unit tests** reach. The connections to the real PostgreSQL, Redis, Kafka, MongoDB, Elasticsearch and S3 are mostly exercised by the conformance suite, the chaos and load runs and the owner's hand tests, which JaCoCo does not see. **platform** is the low one (73 %) for that reason: its Kafka classes need a broker. A low number is not a finding by itself.
- Line coverage says a line ran, not that something was checked. The gate keeps the number from sliding; it does not say the tests are good.
- There is no gate on branches, and none on the changed lines of a pull request (a tool such as Codecov or Sonar would add that; nothing here needs an account outside GitHub).
- The list of least covered classes is the useful part. On 1 Jan 2027 (before WP-Q2) it showed, in **platform**: `GrpcClientCall`, `EventReader`, `KafkaEventPublisher` and `PlatformConfiguration` at 0 %, `RetryingConsumer` at 41 %, `DlqReplay` at 52 %; in **account**: `UsersController` at 0 % (its routes are covered by the e2e and conformance runs) and `OutboxRelayLoop` at 4 %; in **catalog**, `GraphQlErrorCodes` at 65 %. `GrpcClientCall`, which carried the most logic for a 0 (retries, deadline, circuit breaker, the mapping of gRPC status to problem codes), got its unit tests in WP-Q2 and left the list; platform went from 58.8 to 61.5 %. `RetryingConsumer` (41 %) got the tests of its loop in WP-Q3 (platform 67.0 %); `EventReader` and `KafkaEventPublisher` (both 0 %, the second against a mock producer) got theirs in WP-Q4 (platform 72.6 %). `OutboxRelayLoop` (4 %, the thread of the outbox relay) got its tests in WP-Q5 (account 84.9 %). `DlqReplay` (52 %, its `ConsumerSource`) got its tests in WP-Q6 (platform 74.7 %; the class is at 72 %, the rest is `main` and the argument parsing). `PlatformConfiguration` (0 %), `Startup` (58 %) and `ProblemExceptionHandler` (58 %) got theirs in WP-Q7 (platform 86.6 %): the handler's remaining methods one by one, and the wiring on a real server (a test application with `@PlatformApplication`, its own JWKS and signed tokens). `Startup.run` with a missing variable ends the JVM with `System.exit` and is left to the conformance check C1. `UsersController` (0 %), `OutboxMetrics` (76 %) and `RetentionJobs` (80 %) got theirs in WP-Q8 (account 89.8 %): the controller with a standalone MockMvc and the real problem handler, the metrics on a real OpenTelemetry SDK with an in-memory reader. **What is left** (each class under 93 %, 30 lines or more): in account `HttpKeycloakAdmin` (84 %), `OutboxRelay` (84 %), `HttpKeycloakTokens` (86 %); in catalog `GraphQlErrorCodes` (65 %) and `GraphQlProblems` (79 %). None of them carries more risk than what the conformance suite already exercises; further tests there are optional.
