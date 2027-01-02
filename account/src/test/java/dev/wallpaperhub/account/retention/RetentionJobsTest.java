package dev.wallpaperhub.account.retention;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.wallpaperhub.platform.lock.RedisLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

/** The lock around the two jobs: one instance does the work, and the lock is always given back. */
class RetentionJobsTest {

    private RetentionService service;
    private RedisLock lock;
    private RetentionJobs jobs;

    @BeforeEach
    void setUp() {
        service = mock(RetentionService.class);
        lock = mock(RedisLock.class);
        jobs = new RetentionJobs(service, lock);
        when(lock.acquire("purge-users", RetentionJobs.LOCK_VALIDITY)).thenReturn("token-1");
        when(lock.acquire("outbox-cleanup", RetentionJobs.LOCK_VALIDITY)).thenReturn("token-2");
        when(service.purgeUsers()).thenReturn(new RetentionService.Purge(0, 0));
    }

    @Test
    void thePurgeRunsUnderItsLockAndGivesItBack() {
        jobs.purgeUsers();

        verify(service).purgeUsers();
        verify(lock).release("purge-users", "token-1");
    }

    @Test
    void thePurgeDoesNothingWhenAnotherInstanceHoldsTheLock() {
        when(lock.acquire("purge-users", RetentionJobs.LOCK_VALIDITY)).thenReturn(null);

        jobs.purgeUsers();

        verify(service, never()).purgeUsers();
        verify(lock, never()).release(any(), any());
    }

    @Test
    void aFailingPurgeGivesTheLockBackAndDoesNotEscape() {
        when(service.purgeUsers()).thenThrow(new IllegalStateException("database is down"));

        jobs.purgeUsers();

        verify(lock).release("purge-users", "token-1");
    }

    @Test
    void theOutboxCleanupRunsUnderItsOwnLock() {
        jobs.cleanOutbox();

        verify(service).cleanOutbox();
        verify(lock).release("outbox-cleanup", "token-2");
    }

    @Test
    void theOutboxCleanupDoesNothingWhenAnotherInstanceHoldsTheLock() {
        when(lock.acquire("outbox-cleanup", RetentionJobs.LOCK_VALIDITY)).thenReturn(null);

        jobs.cleanOutbox();

        verify(service, never()).cleanOutbox();
    }

    @Test
    void aFailingCleanupGivesTheLockBackAndDoesNotEscape() {
        doThrow(new IllegalStateException("database is down")).when(service).cleanOutbox();

        jobs.cleanOutbox();

        verify(lock).release("outbox-cleanup", "token-2");
    }

    @Test
    void theScheduledPurgeIsThePurgeUnderItsLock() {
        jobs.scheduledPurge();

        verify(service).purgeUsers();
        verify(lock).release("purge-users", "token-1");
    }

    @Test
    void theScheduledCleanupIsTheCleanupUnderItsLock() {
        jobs.scheduledOutboxCleanup();

        verify(service).cleanOutbox();
        verify(lock).release("outbox-cleanup", "token-2");
    }

    @Test
    void aPurgeThatRemovedOrFailedOnUsersStillGivesTheLockBack() {
        when(service.purgeUsers()).thenReturn(new RetentionService.Purge(3, 1));

        jobs.purgeUsers();

        verify(lock).release("purge-users", "token-1");
    }

    @Test
    void aCleanupThatRemovedRowsStillGivesTheLockBack() {
        when(service.cleanOutbox()).thenReturn(5);

        jobs.cleanOutbox();

        verify(lock).release("outbox-cleanup", "token-2");
    }

    @Test
    void bothJobsRunEveryDayAfterAFirstDelayOfFiveMinutesUnlessTheConfigSaysOtherwise() throws NoSuchMethodException {
        for (String name : new String[] {"scheduledPurge", "scheduledOutboxCleanup"}) {
            Scheduled scheduled = RetentionJobs.class.getDeclaredMethod(name).getAnnotation(Scheduled.class);

            assertThat(scheduled.fixedDelayString()).as(name).isEqualTo("${account.retention.interval:PT24H}");
            assertThat(scheduled.initialDelayString()).as(name).isEqualTo("${account.retention.initial-delay:PT5M}");
        }
    }
}
