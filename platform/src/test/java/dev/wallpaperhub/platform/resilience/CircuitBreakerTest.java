package dev.wallpaperhub.platform.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class CircuitBreakerTest {

    private final AtomicLong nanos = new AtomicLong();
    private final CircuitBreaker breaker = new CircuitBreaker(3, Duration.ofSeconds(10), nanos::get);

    private void fail(int times) {
        for (int i = 0; i < times; i++) {
            assertThat(breaker.allow()).isTrue();
            breaker.failure();
        }
    }

    @Test
    void opensAfterTheThresholdOfFailuresInARow() {
        fail(2);
        assertThat(breaker.isOpen()).isFalse();
        breaker.success(); // a success starts the count again
        fail(2);
        assertThat(breaker.isOpen()).isFalse();

        fail(1);

        assertThat(breaker.isOpen()).isTrue();
        assertThat(breaker.allow()).isFalse();
    }

    @Test
    void letsOneCallThroughAfterTheOpenTimeAndClosesOnSuccess() {
        fail(3);
        nanos.set(Duration.ofSeconds(10).toNanos());

        assertThat(breaker.allow()).isTrue(); // the trial
        assertThat(breaker.allow()).isFalse(); // only one at a time
        breaker.success();

        assertThat(breaker.isOpen()).isFalse();
        assertThat(breaker.allow()).isTrue();
    }

    @Test
    void aFailedTrialOpensItForAnotherPeriod() {
        fail(3);
        nanos.set(Duration.ofSeconds(10).toNanos());
        assertThat(breaker.allow()).isTrue();
        breaker.failure();

        assertThat(breaker.allow()).isFalse();
        nanos.set(Duration.ofSeconds(19).toNanos());
        assertThat(breaker.allow()).isFalse();
        nanos.set(Duration.ofSeconds(20).toNanos());
        assertThat(breaker.allow()).isTrue();
    }

    @Test
    void theStateIsClosedThenOpenThenHalfOpenAndClosedAgainAfterASuccess() {
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.CLOSED);
        fail(2);
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.CLOSED);

        fail(1);
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.OPEN);
        nanos.set(Duration.ofSeconds(9).toNanos());
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.OPEN);

        nanos.set(Duration.ofSeconds(10).toNanos());
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.HALF_OPEN); // the time is up, no call has tried yet
        assertThat(breaker.allow()).isTrue();
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.HALF_OPEN); // the trial is running
        breaker.success();
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.CLOSED);
    }

    @Test
    void aFailedTrialIsOpenAgain() {
        fail(3);
        nanos.set(Duration.ofSeconds(10).toNanos());
        assertThat(breaker.allow()).isTrue();
        breaker.failure();

        assertThat(breaker.state()).isEqualTo(CircuitBreaker.OPEN);
    }
}
