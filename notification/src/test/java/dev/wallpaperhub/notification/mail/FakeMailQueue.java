package dev.wallpaperhub.notification.mail;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The queue in memory: {@link #enqueue} is idempotent by job id, {@link #down} makes every call fail like a Redis that does not answer. */
public class FakeMailQueue implements MailQueue {

    public final Map<String, MailJob> waiting = new LinkedHashMap<>();
    public final List<MailJob> done = new ArrayList<>();
    public final Map<String, String> dead = new LinkedHashMap<>();
    public final Map<String, Duration> delays = new LinkedHashMap<>();
    public final Set<String> seen = new HashSet<>();
    public boolean down;

    private void check() {
        if (down) {
            throw new IllegalStateException("redis is down");
        }
    }

    @Override
    public boolean enqueue(MailJob job) {
        check();
        if (!seen.add(job.id())) {
            return false;
        }
        waiting.put(job.id(), job);
        return true;
    }

    @Override
    public List<MailJob> claim(int max, Duration lease) {
        check();
        List<MailJob> taken = new ArrayList<>();
        for (MailJob job : new ArrayList<>(waiting.values())) {
            if (taken.size() < max && !delays.containsKey(job.id())) {
                taken.add(job);
            }
        }
        return taken;
    }

    @Override
    public void done(MailJob job) {
        check();
        waiting.remove(job.id());
        done.add(job);
    }

    @Override
    public void retry(MailJob job, Duration delay) {
        check();
        waiting.put(job.id(), job.nextAttempt());
        delays.put(job.id(), delay);
    }

    @Override
    public void deadLetter(MailJob job, String reason) {
        check();
        waiting.remove(job.id());
        dead.put(job.id(), reason);
    }

    @Override
    public long depth() {
        check();
        return waiting.size();
    }

    @Override
    public long deadLetters() {
        check();
        return dead.size();
    }
}
