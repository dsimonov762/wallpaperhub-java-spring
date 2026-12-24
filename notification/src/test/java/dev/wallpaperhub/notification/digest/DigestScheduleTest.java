package dev.wallpaperhub.notification.digest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.RedisSupport;
import dev.wallpaperhub.notification.account.FakeUserDirectory;
import dev.wallpaperhub.notification.mail.FakeMailQueue;
import dev.wallpaperhub.notification.mail.MailComposer;
import dev.wallpaperhub.notification.preferences.FakePreferencesStore;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.lock.RedisLock;
import dev.wallpaperhub.platform.problem.AppException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

/** {@code lock:digest} on a real Redis: the run happens once, however often the timers fire. */
@EnabledIf("dev.wallpaperhub.notification.RedisSupport#dockerAvailable")
class DigestScheduleTest {

    private final AtomicInteger runs = new AtomicInteger();
    private StringRedisTemplate redis;
    private final ScheduledExecutorService retries = mock(ScheduledExecutorService.class);
    private boolean catalogDown;
    private DigestSchedule schedule;

    @BeforeEach
    void start() {
        redis = RedisSupport.freshRedis();
        Messages messages = Messages.load(JsonMapper.builder().build());
        DigestProperties properties = new DigestProperties(true, "0 0 9 * * MON", "UTC", 5, Duration.ofHours(1));
        DigestJob job = new DigestJob(
                count -> {
                    runs.incrementAndGet();
                    if (catalogDown) {
                        throw AppException.dependencyDown("catalog");
                    }
                    return List.of(new DigestItem("Misty Pines", "Alice"));
                },
                action -> {},
                new FakePreferencesStore(),
                new FakeUserDirectory(),
                new MailComposer(messages, Fixtures.clock()),
                new FakeMailQueue(),
                messages,
                properties,
                Fixtures.clock());
        schedule = new DigestSchedule(new RedisLock(redis), job, properties, retries);
    }

    @Test
    void theSecondTimerOfTheSameWeekFindsTheLockAndSkips() {
        schedule.run();
        schedule.run();

        assertThat(runs).hasValue(1);
        assertThat(redis.getExpire("lock:digest")).isBetween(3000L, 3600L);
    }

    @Test
    void aRunThatMissedSomebodyIsTriedAgainAndThenGivenUp() {
        catalogDown = true;
        ArgumentCaptor<Runnable> next = ArgumentCaptor.forClass(Runnable.class);

        schedule.run();
        for (int retry = 0; retry < DigestSchedule.RETRY_AFTER.size(); retry++) {
            verify(retries, times(retry + 1)).schedule(next.capture(), anyLong(), eq(TimeUnit.MILLISECONDS));
            next.getValue().run();
        }

        assertThat(runs).hasValue(4);
        verify(retries, times(3)).schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS));
    }

    @Test
    void aCompleteRunIsNotTriedAgain() {
        schedule.run();

        verifyNoInteractions(retries);
    }

    @Test
    void aRunThatMayNotHappenBecauseSomeoneHoldsTheLockLeavesNoTrace() {
        redis.opsForValue().set("lock:digest", "another-instance");

        schedule.run();

        assertThat(runs).hasValue(0);
        assertThat(redis.opsForValue().get("lock:digest")).isEqualTo("another-instance");
    }
}
