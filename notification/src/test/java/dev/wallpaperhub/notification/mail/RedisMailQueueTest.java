package dev.wallpaperhub.notification.mail;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.notification.RedisSupport;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

/** {@code queue:email:*} on a real Redis: the scripts, the leases that run out, the retries and the dead-letter list. */
@EnabledIf("dev.wallpaperhub.notification.RedisSupport#dockerAvailable")
class RedisMailQueueTest {

    private static final Duration LEASE = Duration.ofSeconds(60);

    private StringRedisTemplate redis;
    private MutableClock clock;
    private RedisMailQueue queue;

    @BeforeEach
    void setUp() {
        redis = RedisSupport.freshRedis();
        clock = new MutableClock(Instant.parse("2026-12-01T10:00:00Z"));
        queue = new RedisMailQueue(redis, JsonMapper.builder().build(), clock);
    }

    private static MailJob job(String id) {
        return new MailJob(id, "u1", "alice@example.org", "Subject “q”", "Body ü\n\nmore", 1);
    }

    private List<String> ids(List<MailJob> jobs) {
        return jobs.stream().map(MailJob::id).toList();
    }

    @Test
    void aQueuedJobIsClaimedWithAllItsFields() {
        assertThat(queue.enqueue(job("eml_1"))).isTrue();

        List<MailJob> claimed = queue.claim(10, LEASE);

        assertThat(claimed).containsExactly(job("eml_1"));
        assertThat(queue.depth()).isEqualTo(1);
    }

    @Test
    void theSameIdIsQueuedOnce() {
        assertThat(queue.enqueue(job("eml_1"))).isTrue();
        assertThat(queue.enqueue(job("eml_1"))).isFalse();

        assertThat(queue.claim(10, LEASE)).hasSize(1);
    }

    @Test
    void aJobThatIsSentAlreadyIsNotMadeAgainByARepeatedEvent() {
        queue.enqueue(job("eml_1"));
        queue.done(queue.claim(10, LEASE).get(0));

        assertThat(queue.enqueue(job("eml_1"))).isFalse();

        assertThat(queue.claim(10, LEASE)).isEmpty();
        assertThat(queue.depth()).isZero();
        assertThat(redis.hasKey(RedisMailQueue.JOB + "eml_1")).isFalse();
    }

    @Test
    void aClaimedJobIsNotClaimedAgainWhileItsLeaseRuns() {
        queue.enqueue(job("eml_1"));
        queue.claim(10, LEASE);
        clock.advance(Duration.ofSeconds(59));

        assertThat(queue.claim(10, LEASE)).isEmpty();
    }

    @Test
    void aJobWhoseWorkerDiedComesBackAfterTheLease() {
        queue.enqueue(job("eml_1"));
        queue.claim(10, LEASE);
        clock.advance(Duration.ofSeconds(61));

        assertThat(ids(queue.claim(10, LEASE))).containsExactly("eml_1");
    }

    @Test
    void theMostJobsAreTakenAndTheRestWaits() {
        for (int i = 0; i < 5; i++) {
            queue.enqueue(job("eml_" + i));
        }

        assertThat(queue.claim(2, LEASE)).hasSize(2);
        assertThat(queue.claim(10, LEASE)).hasSize(3);
    }

    @Test
    void aRetryIsDueAfterTheDelayWithOneAttemptMore() {
        queue.enqueue(job("eml_1"));
        MailJob taken = queue.claim(10, LEASE).get(0);

        queue.retry(taken, Duration.ofSeconds(10));

        assertThat(queue.claim(10, LEASE)).isEmpty();
        clock.advance(Duration.ofSeconds(10));
        List<MailJob> again = queue.claim(10, LEASE);
        assertThat(again).hasSize(1);
        assertThat(again.get(0).attempt()).isEqualTo(2);
        assertThat(again.get(0).body()).isEqualTo(taken.body());
    }

    @Test
    void aRetryLeavesTheLeaseSoTheJobIsNotInBothSets() {
        queue.enqueue(job("eml_1"));
        queue.retry(queue.claim(10, LEASE).get(0), Duration.ofSeconds(10));

        assertThat(redis.opsForZSet().score(RedisMailQueue.PROCESSING, "eml_1")).isNull();
        assertThat(redis.opsForZSet().score(RedisMailQueue.DUE, "eml_1")).isNotNull();
        assertThat(queue.depth()).isEqualTo(1);
    }

    @Test
    void aDeadJobIsInTheListWithTheReasonAndOutOfTheQueue() {
        queue.enqueue(job("eml_1"));
        queue.deadLetter(queue.claim(10, LEASE).get(0), "refused");

        assertThat(queue.depth()).isZero();
        assertThat(redis.hasKey(RedisMailQueue.JOB + "eml_1")).isFalse();
        List<String> dead = redis.opsForList().range(RedisMailQueue.DEAD, 0, -1);
        assertThat(dead).hasSize(1);
        assertThat(dead.get(0)).contains("eml_1").contains("refused");
        long month = 30L * 24 * 3600;
        assertThat(redis.getExpire(RedisMailQueue.DEAD)).isBetween(month - 100, month);
    }

    @Test
    void theDeadLetterListKeepsTheNewestThousand() {
        for (int i = 0; i < 1005; i++) {
            queue.deadLetter(job("eml_" + i), "x");
        }

        assertThat(redis.opsForList().size(RedisMailQueue.DEAD)).isEqualTo(1000);
        assertThat(redis.opsForList().index(RedisMailQueue.DEAD, 0)).contains("eml_1004");
    }

    @Test
    void aLeasedJobWithoutContentIsDroppedAndDoesNotStayLeased() {
        queue.enqueue(job("eml_1"));
        redis.delete(RedisMailQueue.JOB + "eml_1");

        assertThat(queue.claim(10, LEASE)).isEmpty();

        assertThat(queue.depth()).isZero();
    }

    @Test
    void theJobAndTheMarkerExpireAfterSevenDays() {
        queue.enqueue(job("eml_1"));

        Long job = redis.getExpire(RedisMailQueue.JOB + "eml_1");
        Long seen = redis.getExpire(RedisMailQueue.SEEN + "eml_1");
        assertThat(job).isBetween(604_000L, 604_800L);
        assertThat(seen).isBetween(604_000L, 604_800L);
    }
}
