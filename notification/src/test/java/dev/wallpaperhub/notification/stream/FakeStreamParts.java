package dev.wallpaperhub.notification.stream;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** The three Redis-backed parts of the streams, in memory. */
final class FakeStreamParts {

    private FakeStreamParts() {}

    static final class Tickets implements TicketStore {
        final Map<String, String> issued = new HashMap<>();
        private int counter;

        @Override
        public String issue(String userId) {
            String ticket = "ticket-" + ++counter;
            issued.put(ticket, userId);
            return ticket;
        }

        @Override
        public Optional<String> redeem(String ticket) {
            return Optional.ofNullable(issued.remove(ticket));
        }
    }

    static final class Leases implements ConnectionLeases {
        final List<String> held = new CopyOnWriteArrayList<>();
        final AtomicInteger renewed = new AtomicInteger();
        final AtomicBoolean down = new AtomicBoolean();
        volatile boolean refuse;

        @Override
        public boolean acquire(String userId, String connectionId, int max, long nowMillis, long leaseMillis) {
            if (refuse) {
                return false;
            }
            held.add(connectionId);
            return true;
        }

        @Override
        public void renew(String userId, String connectionId, long nowMillis, long leaseMillis) {
            if (down.get()) {
                throw new IllegalStateException("redis is down");
            }
            renewed.incrementAndGet();
        }

        @Override
        public void release(String userId, String connectionId) {
            held.remove(connectionId);
        }
    }

    static final class Live implements LiveChannel {
        private final Map<String, List<Consumer<String>>> listeners = new ConcurrentHashMap<>();

        @Override
        public Subscription subscribe(String userId, Consumer<String> frames) {
            List<Consumer<String>> list = listeners.computeIfAbsent(userId, k -> new CopyOnWriteArrayList<>());
            list.add(frames);
            return () -> list.remove(frames);
        }

        /** Publishes a frame to the subscribers of the user, as Redis would. */
        void publish(String userId, String frame) {
            for (Consumer<String> listener : new ArrayList<>(listeners.getOrDefault(userId, List.of()))) {
                listener.accept(frame);
            }
        }

        int subscribers(String userId) {
            return listeners.getOrDefault(userId, List.of()).size();
        }
    }
}
