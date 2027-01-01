# Test coverage

JaCoCo measures which lines the **unit tests** run (`./mvnw verify`); the numbers come with every CI run, and `verify` fails when a module falls below its minimum.

## Where to look

- **In CI:** the job `build and unit tests` ends with a table in its summary (lines and branches per module, plus the least covered classes), and uploads the HTML reports as the artifact `coverage`.
- **Locally:** `./mvnw verify`, then open `<module>/target/site/jacoco/index.html`. `scripts/coverage-summary.py` prints the same table from those reports. `-Djacoco.skip=true` switches the agent off.

## The minimum, and how it moves

Each module sets `coverage.minimum` in its own POM: the share of covered lines that `verify` accepts. The value is what the tests reached on the first run (1 Jan 2027) minus two points, so an ordinary change does not trip it. It **only goes up**: when a module's number has risen, the pull request that raised it also raises the minimum. Lowering one needs a sentence in the pull request that says why.

| Module | Lines on 1 Jan 2027 | Minimum |
|---|---|---|
| account | 51.2 % | 49 % |
| catalog | 59.1 % | 57 % |
| media | 91.5 % | 89 % |
| notification | 50.7 % | 48 % |
| platform | 58.8 % | 56 % |

## What the number means, and does not

- It counts what **unit tests** reach. The adapters to PostgreSQL, Redis, Kafka, MongoDB, Elasticsearch and S3 are mostly exercised by the conformance suite, the chaos and load runs and the owner's hand tests, which JaCoCo does not see. That is why media (image pipeline, plain code) is at 92 % and the services with many adapters are near 50 %. A low number is not a finding by itself.
- Line coverage says a line ran, not that something was checked. The gate keeps the number from sliding; it does not say the tests are good.
- There is no gate on branches, and none on the changed lines of a pull request (a tool such as Codecov or Sonar would add that; nothing here needs an account outside GitHub).
- The classes that are known to have no unit test (`GrpcClientCall`, `DlqReplay.ConsumerSource`) show in the list of least covered classes when they are large enough.
