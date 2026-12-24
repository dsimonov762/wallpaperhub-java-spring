package dev.wallpaperhub.notification.stream;

/** Counts the push connections (SSE streams and WebSockets) that are open on this instance: the metric {@code sse_connections_active}. */
public interface ConnectionGauge {

    /** Nothing is counted (tests). */
    ConnectionGauge NONE = new ConnectionGauge() {
        @Override
        public void opened() {}

        @Override
        public void closed() {}
    };

    /** A connection is open. */
    void opened();

    /** A connection that was reported open has ended; called once for each. */
    void closed();
}
