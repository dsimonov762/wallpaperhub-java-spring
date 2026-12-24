package dev.wallpaperhub.notification.digest;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.RedisSupport;
import dev.wallpaperhub.notification.account.FakeUserDirectory;
import dev.wallpaperhub.notification.mail.FakeMailQueue;
import dev.wallpaperhub.notification.mail.MailComposer;
import dev.wallpaperhub.notification.preferences.FakePreferencesStore;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.lock.RedisLock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

/** {@code lock:digest} on a real Redis: the run happens once, however often the timers fire. */
@EnabledIf("dev.wallpaperhub.notification.RedisSupport#dockerAvailable")
class DigestScheduleTest {

    private final AtomicInteger runs = new AtomicInteger();
    private StringRedisTemplate redis;
    private DigestSchedule schedule;

    @BeforeEach
    void start() {
        redis = RedisSupport.freshRedis();
        Messages messages = Messages.load(JsonMapper.builder().build());
        DigestProperties properties = new DigestProperties(true, "0 0 9 * * MON", "UTC", 5, Duration.ofHours(1));
        DigestJob job = new DigestJob(
                count -> {
                    runs.incrementAndGet();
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
        schedule = new DigestSchedule(new RedisLock(redis), job, properties);
    }

    @Test
    void theSecondTimerOfTheSameWeekFindsTheLockAndSkips() {
        schedule.run();
        schedule.run();

        assertThat(runs).hasValue(1);
        assertThat(redis.getExpire("lock:digest")).isBetween(3000L, 3600L);
    }

    @Test
    void aRunThatMayNotHappenBecauseSomeoneHoldsTheLockLeavesNoTrace() {
        redis.opsForValue().set("lock:digest", "another-instance");

        schedule.run();

        assertThat(runs).hasValue(0);
        assertThat(redis.opsForValue().get("lock:digest")).isEqualTo("another-instance");
    }
}
