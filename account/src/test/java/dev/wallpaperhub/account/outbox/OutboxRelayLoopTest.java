package dev.wallpaperhub.account.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class OutboxRelayLoopTest {

    @Test
    void theBackoffDoublesUpToItsLimit() {
        Duration max = Duration.ofSeconds(30);
        Duration wait = Duration.ofMillis(500);
        Duration[] expected = {
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofSeconds(4),
            Duration.ofSeconds(8),
            Duration.ofSeconds(16),
            Duration.ofSeconds(30),
            Duration.ofSeconds(30)
        };
        for (Duration next : expected) {
            wait = OutboxRelayLoop.nextBackoff(wait, max);
            assertThat(wait).isEqualTo(next);
        }
    }
}
