package dev.wallpaperhub.media.asset;

import dev.wallpaperhub.media.pipeline.Job;
import dev.wallpaperhub.media.pipeline.JobQueue;
import dev.wallpaperhub.platform.problem.AppException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** A job queue in memory; {@code down} makes it fail like a Redis that cannot be reached. */
final class FakeQueue implements JobQueue {

    final List<String> enqueued = new ArrayList<>();
    volatile boolean down;

    @Override
    public void enqueue(String assetId) {
        if (down) {
            throw AppException.dependencyDown("redis");
        }
        enqueued.add(assetId);
    }

    @Override
    public Optional<Job> poll() {
        return Optional.empty();
    }

    @Override
    public void retry(Job job) {}

    @Override
    public void deadLetter(Job job, String reason) {}

    @Override
    public long depth() {
        return enqueued.size();
    }
}
