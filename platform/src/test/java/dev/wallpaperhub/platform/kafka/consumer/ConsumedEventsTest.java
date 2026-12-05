package dev.wallpaperhub.platform.kafka.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/** The key and the NX of the dedupe, with Redis replaced. */
class ConsumedEventsTest {

    private static final Duration TTL = Duration.ofDays(7);

    private StringRedisTemplate redis;
    private ValueOperations<String, String> values;
    private ConsumedEvents consumed;

    @BeforeEach
    @SuppressWarnings("unchecked") // a mock of a generic type
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        consumed = new ConsumedEvents(redis, "account", TTL);
    }

    @Test
    void theFirstClaimWinsUnderTheKeyOfTheService() {
        when(values.setIfAbsent("dedup:account:evt-1", "1", TTL)).thenReturn(true);

        assertThat(consumed.claim("evt-1")).isTrue();
    }

    @Test
    void aSecondClaimLoses() {
        when(values.setIfAbsent("dedup:account:evt-1", "1", TTL)).thenReturn(false);

        assertThat(consumed.claim("evt-1")).isFalse();
    }

    @Test
    void aReleaseDeletesTheKey() {
        consumed.release("evt-1");

        verify(redis).delete("dedup:account:evt-1");
    }
}
