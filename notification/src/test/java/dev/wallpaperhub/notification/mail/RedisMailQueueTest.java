package dev.wallpaperhub.notification.mail;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.notification.RedisSupport;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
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
        return new MailJob(id, "u1", "alice@example.org", "Subject “q”", "Body ü\n\nmore", 1, "welcome", 1_000L);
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

    @Test
    void theDeadLettersAreCounted() {
        assertThat(queue.deadLetters()).isZero();

        queue.deadLetter(job("eml_1"), "x");
        queue.deadLetter(job("eml_2"), "y");

        assertThat(queue.deadLetters()).isEqualTo(2);
    }

    private long requeue(int max) throws IOException {
        // the file that a person runs (notification/ops); the working directory of the tests is the module
        String text = Files.readString(Path.of("ops/requeue-dead-mail.lua"));
        DefaultRedisScript<Long> script = new DefaultRedisScript<>(text, Long.class);
        Long moved = redis.execute(
                script,
                List.of(RedisMailQueue.DEAD, RedisMailQueue.DUE),
                Long.toString(clock.millis()),
                Integer.toString(max));
        return moved == null ? -1 : moved;
    }

    @Test
    void theRequeueScriptGivesADeadMailAFreshStart() throws IOException {
        queue.enqueue(job("eml_1"));
        MailJob taken = queue.claim(10, LEASE).get(0);
        queue.retry(taken, Duration.ZERO);
        MailJob lastTry = queue.claim(10, LEASE).get(0);
        queue.deadLetter(lastTry, "gave up after 24 h: down");
        clock.advance(Duration.ofDays(2));

        assertThat(requeue(100)).isEqualTo(1);

        assertThat(queue.deadLetters()).isZero();
        List<MailJob> again = queue.claim(10, LEASE);
        assertThat(again).hasSize(1);
        MailJob job = again.get(0);
        assertThat(job.id()).isEqualTo("eml_1");
        assertThat(job.attempt()).isEqualTo(1);
        assertThat(job.createdAt()).isEqualTo(clock.millis());
        assertThat(job.template()).isEqualTo("welcome");
        assertThat(job.to()).isEqualTo("alice@example.org");
        assertThat(job.body()).isEqualTo(taken.body());
    }

    @Test
    void theRequeueScriptTakesTheOldestFirstAndNoMoreThanAsked() throws IOException {
        queue.deadLetter(job("eml_old"), "x");
        queue.deadLetter(job("eml_mid"), "x");
        queue.deadLetter(job("eml_new"), "x");

        assertThat(requeue(2)).isEqualTo(2);

        assertThat(ids(queue.claim(10, LEASE))).containsExactlyInAnyOrder("eml_old", "eml_mid");
        assertThat(queue.deadLetters()).isEqualTo(1);
        assertThat(redis.opsForList().index(RedisMailQueue.DEAD, 0)).contains("eml_new");
    }

    @Test
    void theRequeueScriptLeavesAnEntryItCannotReadOnTheList() throws IOException {
        redis.opsForList().leftPush(RedisMailQueue.DEAD, "not json at all");
        queue.deadLetter(job("eml_1"), "x");

        assertThat(requeue(100)).isEqualTo(1);

        assertThat(redis.opsForList().range(RedisMailQueue.DEAD, 0, -1)).containsExactly("not json at all");
    }
}
