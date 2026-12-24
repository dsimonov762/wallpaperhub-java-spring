package dev.wallpaperhub.notification.mail;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link MailQueue} on the notification instance of Redis (AOF on):
 *
 * <ul>
 *   <li>{@code queue:email:due}: a sorted set, member = job id, score = when it is due (ms).
 *   <li>{@code queue:email:processing}: the same for the leased jobs, score = the end of the lease.
 *   <li>{@code queue:email:job:{id}}: the job as JSON (7 days).
 *   <li>{@code queue:email:seen:{id}}: a marker (7 days) that makes {@link #enqueue} idempotent even after the job is gone.
 *   <li>{@code queue:email:dead}: a list of the newest 1000 jobs that failed for good, with the reason (30 days).
 * </ul>
 *
 * Every change of more than one key is one Lua script. The jobs hold addresses: nothing here logs a job, only its id.
 */
public class RedisMailQueue implements MailQueue {

    static final String DUE = "queue:email:due";
    static final String PROCESSING = "queue:email:processing";
    static final String DEAD = "queue:email:dead";
    static final String JOB = "queue:email:job:";
    static final String SEEN = "queue:email:seen:";
    private static final long JOB_TTL_SECONDS = Duration.ofDays(7).toSeconds();
    private static final long DEAD_TTL_SECONDS = Duration.ofDays(30).toSeconds();
    private static final int DEAD_KEPT = 1000;

    private static final DefaultRedisScript<Long> ENQUEUE = script("enqueue-mail.lua", Long.class);
    private static final DefaultRedisScript<String> CLAIM = script("claim-mail.lua", String.class);
    private static final DefaultRedisScript<Long> RETRY = script("retry-mail.lua", Long.class);
    private static final DefaultRedisScript<Long> DEAD_LETTER = script("dead-mail.lua", Long.class);
    private static final Logger LOG = LoggerFactory.getLogger(RedisMailQueue.class);

    private final StringRedisTemplate redis;
    private final JsonMapper mapper;
    private final Clock clock;

    public RedisMailQueue(StringRedisTemplate redis, JsonMapper mapper, Clock clock) {
        this.redis = redis;
        this.mapper = mapper;
        this.clock = clock;
    }

    private static <T> DefaultRedisScript<T> script(String name, Class<T> result) {
        DefaultRedisScript<T> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("redis/" + name));
        script.setResultType(result);
        return script;
    }

    @Override
    public boolean enqueue(MailJob job) {
        Long added = redis.execute(
                ENQUEUE,
                List.of(SEEN + job.id(), JOB + job.id(), DUE),
                mapper.writeValueAsString(job),
                Long.toString(clock.millis()),
                job.id(),
                Long.toString(JOB_TTL_SECONDS));
        return added != null && added == 1;
    }

    @Override
    public List<MailJob> claim(int max, Duration lease) {
        long now = clock.millis();
        String ids = redis.execute(
                CLAIM,
                List.of(DUE, PROCESSING),
                Long.toString(now),
                Long.toString(now + lease.toMillis()),
                Integer.toString(max));
        List<MailJob> jobs = new ArrayList<>();
        if (ids == null || ids.isEmpty()) {
            return jobs;
        }
        for (String id : ids.split(",", -1)) {
            MailJob job = read(id);
            if (job == null) {
                // the job is gone (it expired, or nobody wrote it): nothing to send, and it must not stay leased
                redis.opsForZSet().remove(PROCESSING, id);
                LOG.warn("mail job {} has no content and was dropped", id);
            } else {
                jobs.add(job);
            }
        }
        return jobs;
    }

    private MailJob read(String id) {
        String json = redis.opsForValue().get(JOB + id);
        if (json == null) {
            return null;
        }
        try {
            return mapper.readValue(json, MailJob.class);
        } catch (RuntimeException e) {
            LOG.warn("mail job {} could not be read: {}", id, e.getClass().getSimpleName());
            return null;
        }
    }

    @Override
    public void done(MailJob job) {
        redis.opsForZSet().remove(PROCESSING, job.id());
        redis.delete(JOB + job.id());
    }

    @Override
    public void retry(MailJob job, Duration delay) {
        MailJob next = job.nextAttempt();
        redis.execute(
                RETRY,
                List.of(JOB + job.id(), PROCESSING, DUE),
                mapper.writeValueAsString(next),
                Long.toString(clock.millis() + delay.toMillis()),
                job.id(),
                Long.toString(JOB_TTL_SECONDS));
    }

    @Override
    public void deadLetter(MailJob job, String reason) {
        String entry = mapper.writeValueAsString(Map.of("job", job, "reason", reason, "at", clock.millis()));
        redis.execute(
                DEAD_LETTER,
                List.of(JOB + job.id(), PROCESSING, DEAD),
                entry,
                job.id(),
                Integer.toString(DEAD_KEPT),
                Long.toString(DEAD_TTL_SECONDS));
    }

    @Override
    public long depth() {
        Long due = redis.opsForZSet().zCard(DUE);
        Long leased = redis.opsForZSet().zCard(PROCESSING);
        return (due == null ? 0 : due) + (leased == null ? 0 : leased);
    }

    @Override
    public long deadLetters() {
        Long dead = redis.opsForList().size(DEAD);
        return dead == null ? 0 : dead;
    }
}
