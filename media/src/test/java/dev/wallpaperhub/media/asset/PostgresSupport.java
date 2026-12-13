package dev.wallpaperhub.media.asset;

import dev.wallpaperhub.media.audit.AuditTrail;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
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
    private static final Path SCHEMAS = Path.of("..", "contracts", "db-schema", "postgres", "media")
            .toAbsolutePath()
            .normalize();

    private static PostgreSQLContainer postgres;

    private PostgresSupport() {}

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
            postgres = new PostgreSQLContainer(IMAGE);
            // every migration of the contract; the entrypoint runs them in name order (V1, V2, ...)
            for (Path file : migrations()) {
                postgres.withCopyFileToContainer(
                        MountableFile.forHostPath(file), "/docker-entrypoint-initdb.d/" + file.getFileName());
            }
            // Testcontainers 2.0.5 calls a Postgres container started when its log says ready, without a single
            // connection from the host: a mapped port that never listens would only show in the first test. The port is
            // checked as well, and a container whose port does not answer is replaced by the next attempt.
            postgres.waitingFor(new WaitAllStrategy()
                    .withStrategy(Wait.forLogMessage(".*database system is ready to accept connections.*\\s", 2))
                    .withStrategy(Wait.forListeningPort()));
            // a container that starts but never answers is replaced: three attempts of 30 s each (it answers within
            // seconds or not at all)
            postgres.withStartupAttempts(3).withStartupTimeout(Duration.ofSeconds(30));
            postgres.start();
        }
    }

    private static List<Path> migrations() {
        try (Stream<Path> files = Files.list(SCHEMAS)) {
            return files.filter(file -> file.getFileName().toString().matches("V\\d+__.*\\.sql"))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("the migrations of the media schema cannot be listed", e);
        }
    }

    /** The audit helper of a repository that reads and writes through {@code jdbc}, which must be made from the same {@code dataSource}. */
    public static AuditTrail auditTrail(JdbcClient jdbc, DataSource dataSource) {
        return new AuditTrail(jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
    }

    /** For tests that need the database but not a Spring context: a connection per use, no pool. */
    public static synchronized DataSource dataSource() {
        start();
        return new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }
}
