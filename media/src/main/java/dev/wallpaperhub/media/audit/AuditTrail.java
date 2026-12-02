package dev.wallpaperhub.media.audit;

import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Tells the audit trigger of {@code media_asset} (contracts/db-schema/postgres/media/V2__audit.sql) who is writing. The trigger
 * writes the audit rows by itself but cannot know the caller, so a write made on behalf of a user runs through here: one
 * transaction that first sets {@code app.actor_id} and {@code app.trace_id} (local to the transaction) and then does the work.
 * A write without an actor (the pipeline, the sweeps, the removal for a deleted user) needs no call at all: both values stay
 * empty and the rows say "system".
 */
@Component
public class AuditTrail {

    /** The key of the trace id in the MDC, set by the platform's request filter. */
    private static final String TRACE_ID = "trace_id";

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;

    public AuditTrail(JdbcClient jdbc, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    /** Runs {@code work} in a transaction (or the one that is already open) in which the audit rows name {@code actor}. */
    public <T> T call(UUID actor, Supplier<T> work) {
        return transaction.execute(status -> {
            bind(actor);
            return work.get();
        });
    }

    /** {@link #call} for work without a result. */
    public void run(UUID actor, Runnable work) {
        call(actor, () -> {
            work.run();
            return Boolean.TRUE;
        });
    }

    private void bind(UUID actor) {
        String trace = MDC.get(TRACE_ID);
        // an empty value is "not set" for the trigger; the third argument true keeps the setting to this transaction
        jdbc.sql("select set_config('app.actor_id', :actor, true) || set_config('app.trace_id', :trace, true)")
                .param("actor", actor == null ? "" : actor.toString())
                .param("trace", trace == null ? "" : trace)
                .query(String.class)
                .single();
    }
}
