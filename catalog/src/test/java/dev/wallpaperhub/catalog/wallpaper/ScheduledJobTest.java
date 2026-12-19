package dev.wallpaperhub.catalog.wallpaper;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ScheduledJobTest {

    @Test
    void aRunThatFailsDoesNotStopTheNextOne() throws InterruptedException {
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch third = new CountDownLatch(1);
        Runnable job = () -> {
            int run = runs.incrementAndGet();
            if (run == 1) {
                throw new IllegalStateException("the first run fails");
            }
            if (run == 3) {
                third.countDown();
            }
        };

        try (ScheduledJob scheduled = new ScheduledJob("test", job, Duration.ZERO, Duration.ofMillis(20))) {
            assertThat(third.await(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void nothingRunsBeforeTheInitialDelay() throws InterruptedException {
        AtomicInteger runs = new AtomicInteger();

        try (ScheduledJob scheduled =
                new ScheduledJob("test", runs::incrementAndGet, Duration.ofMinutes(1), Duration.ofMinutes(1))) {
            Thread.sleep(100);
        }

        assertThat(runs).hasValue(0);
    }
}
