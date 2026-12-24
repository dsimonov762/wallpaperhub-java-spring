package dev.wallpaperhub.notification.stream;

import java.util.concurrent.atomic.AtomicInteger;

/** A {@link ConnectionGauge} that a test can read: how many times it was told about an opening and a closing. */
final class CountingGauge implements ConnectionGauge {

    final AtomicInteger opened = new AtomicInteger();
    final AtomicInteger closed = new AtomicInteger();

    @Override
    public void opened() {
        opened.incrementAndGet();
    }

    @Override
    public void closed() {
        closed.incrementAndGet();
    }

    int open() {
        return opened.get() - closed.get();
    }
}
