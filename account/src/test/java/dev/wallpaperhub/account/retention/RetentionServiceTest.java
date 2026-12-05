package dev.wallpaperhub.account.retention;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.wallpaperhub.account.keycloak.KeycloakAdmin;
import dev.wallpaperhub.platform.problem.AppException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;

/** The two daily jobs without their lock and schedule: what is removed, in which order, and when a run stops. */
class RetentionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");
    private static final Instant USER_CUTOFF = NOW.minus(Duration.ofDays(30));
    private static final Instant OUTBOX_CUTOFF = NOW.minus(Duration.ofDays(7));

    private RetentionRepository repository;
    private UserPurger purger;
    private KeycloakAdmin keycloak;
    private Logger serviceLogger;
    private ListAppender<ILoggingEvent> logs;

    private static UUID id(int n) {
        return new UUID(0L, n);
    }

    private static List<UUID> ids(int from, int to) {
        List<UUID> ids = new ArrayList<>();
        for (int n = from; n <= to; n++) {
            ids.add(id(n));
        }
        return ids;
    }

    private RetentionService service(int batchSize, int maxPerRun, int maxFailures) {
        RetentionProperties properties =
                new RetentionProperties(Duration.ofDays(30), Duration.ofDays(7), batchSize, maxPerRun, maxFailures);
        return new RetentionService(repository, purger, keycloak, properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @BeforeEach
    void setUp() {
        repository = mock(RetentionRepository.class);
        purger = mock(UserPurger.class);
        keycloak = mock(KeycloakAdmin.class);
        when(purger.purge(any(), any())).thenReturn(true);
        serviceLogger = (Logger) LoggerFactory.getLogger(RetentionService.class);
        logs = new ListAppender<>();
        logs.start();
        serviceLogger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        serviceLogger.detachAppender(logs);
    }

    @Test
    void aUserIsRemovedFromKeycloakBeforeItsRowIsRemoved() {
        when(repository.deletedBefore(USER_CUTOFF, 100)).thenReturn(List.of(id(1)));

        RetentionService.Purge result = service(100, 1000, 5).purgeUsers();

        assertThat(result).isEqualTo(new RetentionService.Purge(1, 0));
        InOrder order = inOrder(keycloak, purger);
        order.verify(keycloak).deleteUser(id(1));
        order.verify(purger).purge(id(1), USER_CUTOFF);
    }

    @Test
    void aUserWhoseKeycloakUserCannotBeRemovedKeepsItsRowAndTheOthersGoOn() {
        when(repository.deletedBefore(USER_CUTOFF, 100)).thenReturn(List.of(id(1), id(2)));
        doThrow(AppException.dependencyDown("keycloak")).when(keycloak).deleteUser(id(1));

        RetentionService.Purge result = service(100, 1000, 5).purgeUsers();

        assertThat(result).isEqualTo(new RetentionService.Purge(1, 1));
        verify(purger, never()).purge(eq(id(1)), any());
        verify(purger).purge(id(2), USER_CUTOFF);
    }

    @Test
    void anOutageOfKeycloakIsLoggedAsOneLineWithTheReasonAndWithoutStackTrace() {
        when(repository.deletedBefore(USER_CUTOFF, 100)).thenReturn(List.of(id(1)));
        doThrow(AppException.dependencyDown("keycloak")).when(keycloak).deleteUser(id(1));

        service(100, 1000, 5).purgeUsers();

        assertThat(logs.list).hasSize(1);
        ILoggingEvent event = logs.list.get(0);
        assertThat(event.getFormattedMessage())
                .contains("could not be purged, the next run tries again")
                .contains("upstream.unavailable")
                .contains("keycloak");
        assertThat(event.getThrowableProxy()).isNull();
    }

    @Test
    void anUnexpectedFailureIsLoggedWithItsStackTrace() {
        when(repository.deletedBefore(USER_CUTOFF, 100)).thenReturn(List.of(id(1)));
        when(purger.purge(id(1), USER_CUTOFF)).thenThrow(new IllegalStateException("database is down"));

        service(100, 1000, 5).purgeUsers();

        assertThat(logs.list).hasSize(1);
        ILoggingEvent event = logs.list.get(0);
        assertThat(event.getFormattedMessage()).contains("could not be purged, the next run tries again");
        assertThat(event.getThrowableProxy()).isNotNull();
        assertThat(event.getThrowableProxy().getMessage()).isEqualTo("database is down");
    }

    @Test
    void aFailureOfTheRowItselfIsCountedAndTheNextRunTriesAgain() {
        when(repository.deletedBefore(USER_CUTOFF, 100)).thenReturn(List.of(id(1)));
        when(purger.purge(id(1), USER_CUTOFF)).thenThrow(new IllegalStateException("database is down"));

        RetentionService.Purge result = service(100, 1000, 5).purgeUsers();

        assertThat(result).isEqualTo(new RetentionService.Purge(0, 1));
    }

    @Test
    void aRunStopsAfterTheAllowedNumberOfFailures() {
        when(repository.deletedBefore(USER_CUTOFF, 100)).thenReturn(ids(1, 10));
        doThrow(AppException.dependencyDown("keycloak")).when(keycloak).deleteUser(any());

        RetentionService.Purge result = service(100, 1000, 3).purgeUsers();

        assertThat(result).isEqualTo(new RetentionService.Purge(0, 3));
        verify(keycloak, times(3)).deleteUser(any());
    }

    @Test
    void aRunStopsAtTheMaximumPerRun() {
        when(repository.deletedBefore(USER_CUTOFF, 4)).thenReturn(ids(1, 4));

        RetentionService.Purge result = service(4, 6, 5).purgeUsers();

        assertThat(result).isEqualTo(new RetentionService.Purge(6, 0));
        verify(purger, times(6)).purge(any(), any());
    }

    @Test
    void aBatchThatIsNotFullIsTheLastOne() {
        when(repository.deletedBefore(USER_CUTOFF, 4)).thenReturn(ids(1, 3));

        RetentionService.Purge result = service(4, 1000, 5).purgeUsers();

        assertThat(result.purged()).isEqualTo(3);
        verify(repository, times(1)).deletedBefore(USER_CUTOFF, 4);
    }

    @Test
    void nothingToPurgeIsNotAnError() {
        RetentionService.Purge result = service(100, 1000, 5).purgeUsers();

        assertThat(result).isEqualTo(new RetentionService.Purge(0, 0));
        verify(keycloak, never()).deleteUser(any());
    }

    @Test
    void aUserThatAnotherInstanceHasPurgedIsNotCounted() {
        when(repository.deletedBefore(USER_CUTOFF, 100)).thenReturn(List.of(id(1)));
        when(purger.purge(id(1), USER_CUTOFF)).thenReturn(false);

        RetentionService.Purge result = service(100, 1000, 5).purgeUsers();

        assertThat(result).isEqualTo(new RetentionService.Purge(0, 0));
    }

    @Test
    void theOutboxIsCleanedInBatchesUntilABatchIsNotFull() {
        when(repository.deletePublishedBefore(OUTBOX_CUTOFF, 100)).thenReturn(100, 100, 37);

        int removed = service(100, 1000, 5).cleanOutbox();

        assertThat(removed).isEqualTo(237);
        verify(repository, times(3)).deletePublishedBefore(eq(OUTBOX_CUTOFF), anyInt());
    }
}
