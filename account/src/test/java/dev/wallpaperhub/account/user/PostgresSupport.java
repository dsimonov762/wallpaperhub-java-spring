package dev.wallpaperhub.account.user;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.containers.wait.strategy.WaitAllStrategy;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * One PostgreSQL for the tests of this module, started on first use and removed by Testcontainers when the JVM ends. The schema
 * is the contract's own file, loaded by the image's entrypoint: the tests never define tables (AGENTS.md rule 5).
 */
public final class PostgresSupport {

    // the version of the template's docker-compose.yml
    private static final String IMAGE = "postgres:18.7-trixie";
    // surefire runs in the module directory; contracts/ is in the repository root
    private static final Path SCHEMA_DIR = Path.of("..", "contracts", "db-schema", "postgres", "account")
            .toAbsolutePath()
            .normalize();

    private static PostgreSQLContainer postgres;

    private PostgresSupport() {}

    /** {@code V1__init.sql}, {@code V2__...sql}, ...; the entrypoint runs them in name order, which is the version order until V10. */
    private static List<Path> migrations() {
        try (Stream<Path> files = Files.list(SCHEMA_DIR)) {
            return files.filter(f -> f.getFileName().toString().matches("V\\d+__.*\\.sql"))
                    .sorted(Comparator.comparingInt(PostgresSupport::version))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static int version(Path migration) {
        String name = migration.getFileName().toString();
        return Integer.parseInt(name.substring(1, name.indexOf("__")));
    }

    public static boolean dockerAvailable() {
        // Docker Desktop sometimes answers late, and a test that finds no Docker skips itself without a word: ask again
        // first
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                if (DockerClientFactory.instance().isDockerAvailable()) {
                    return true;
                }
            } catch (RuntimeException e) {
                // not available this time
            }
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private static void start() {
        if (postgres == null) {
            PostgreSQLContainer container = new PostgreSQLContainer(IMAGE);
            // every migration of the contract, in version order: the entrypoint runs the files of initdb.d by name
            for (Path migration : migrations()) {
                container.withCopyFileToContainer(
                        MountableFile.forHostPath(migration), "/docker-entrypoint-initdb.d/" + migration.getFileName());
            }
            // Testcontainers 2.0.5 calls a Postgres container started when its log says ready, without a single
            // connection from the host: a mapped port that never listens would only show in the first test. The port is
            // checked as well, and a container whose port does not answer is replaced by the next attempt.
            container.waitingFor(new WaitAllStrategy()
                    .withStrategy(Wait.forLogMessage(".*database system is ready to accept connections.*\\s", 2))
                    .withStrategy(Wait.forListeningPort()));
            // a container that starts but never answers is replaced: three attempts of 30 s each (it answers within
            // seconds or not at all)
            container.withStartupAttempts(3).withStartupTimeout(Duration.ofSeconds(30));
            container.start();
            postgres = container;
        }
    }

    /** For tests that need the database but not a Spring context: a connection per use, no pool. */
    public static synchronized DataSource dataSource() {
        start();
        return new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    public static synchronized void register(DynamicPropertyRegistry registry) {
        start();
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }
}
