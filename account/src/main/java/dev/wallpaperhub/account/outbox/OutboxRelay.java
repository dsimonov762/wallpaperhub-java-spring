package dev.wallpaperhub.account.outbox;

import dev.wallpaperhub.platform.kafka.AvroEvents;
import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.InvalidEventException;
import dev.wallpaperhub.platform.kafka.SchemaLookup;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.avro.AvroRuntimeException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * One batch of the transactional outbox (README 4.3, ADR 0003): take the oldest unpublished rows, encode them as Avro, give them to
 * Kafka, and mark the rows that the broker acknowledged. Everything happens in one transaction, and the rows are taken
 * {@code FOR UPDATE SKIP LOCKED}, so several instances of the service can run a relay at once without publishing a row twice
 * at the same moment; a crash between "acknowledged" and "marked" publishes a row twice, which is the at-least-once of the design
 * (consumers deduplicate on {@code event-id}).
 *
 * <p>Order: the events of one aggregate (one user) are sent in {@code id} order, with the aggregate id as the record key, so they
 * reach one partition in that order. When one of them fails, the later ones of the same aggregate stay unpublished in this batch,
 * and a failed event is not skipped over in later batches either (it is the oldest row, so it is taken first). What is not
 * guaranteed: if a broker failure hits an event whose successor was already acknowledged, the successor is sent a second time after
 * it. Consumers apply snapshots with {@code occurredAt}, so that does no harm.
 *
 * <p>What stops a batch: an event that does not fit its schema ({@link InvalidEventException}) blocks only its own aggregate and
 * the batch goes on; a broker or registry that cannot be reached ends the batch at once ({@link BatchResult#infrastructureDown()}),
 * because every further event would wait for the same timeout.
 */
public class OutboxRelay {

    /** What one batch did. {@code failed} counts the rows that got an error (and an attempt) in this batch. */
    public record BatchResult(int selected, int published, int failed, boolean infrastructureDown) {}

    private record Row(long id, String aggregateId, String topic, String payload, String headers) {}

    private record Sent(Row row, Future<?> future) {}

    private static final String SELECT = """
            select id, aggregate_id, topic, cast(payload as text) as payload, cast(headers as text) as headers
            from outbox_event
            where published_at is null
            order by id
            limit :limit
            for update skip locked
            """;

    /**
     * The batch waits this much longer than the producer's {@code delivery.timeout.ms} (the same {@code sendTimeout}): the producer gives
     * its own verdict first. With equal times the relay gave up in the very moment a broker that was just back took the record, and the
     * next attempt sent it a second time.
     */
    private static final Duration ACK_GRACE = Duration.ofSeconds(2);

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final SchemaLookup schemas;
    private final EventPublisher publisher;
    private final JsonMapper mapper;
    private final int batchSize;
    private final Duration sendTimeout;

    public OutboxRelay(
            JdbcClient jdbc,
            TransactionTemplate transaction,
            SchemaLookup schemas,
            EventPublisher publisher,
            JsonMapper mapper,
            int batchSize,
            Duration sendTimeout) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.schemas = schemas;
        this.publisher = publisher;
        this.mapper = mapper;
        this.batchSize = batchSize;
        this.sendTimeout = sendTimeout;
    }

    public BatchResult publishBatch() {
        BatchResult result = transaction.execute(status -> runBatch());
        return result == null ? new BatchResult(0, 0, 0, false) : result;
    }

    private BatchResult runBatch() {
        List<Row> rows = jdbc.sql(SELECT)
                .param("limit", batchSize)
                .query((rs, n) -> new Row(
                        rs.getLong("id"),
                        rs.getString("aggregate_id"),
                        rs.getString("topic"),
                        rs.getString("payload"),
                        rs.getString("headers")))
                .list();

        Set<String> blocked = new HashSet<>(); // aggregates with an event that failed in this batch
        Map<Long, String> errors = new LinkedHashMap<>();
        List<Sent> sent = new ArrayList<>();
        boolean infrastructureDown = false;

        for (Row row : rows) {
            if (blocked.contains(row.aggregateId())) {
                continue; // an earlier event of this aggregate has not been published: this one waits for it
            }
            try {
                sent.add(new Sent(row, send(row)));
            } catch (InvalidEventException e) {
                blocked.add(row.aggregateId());
                errors.put(row.id(), describe(e));
            } catch (IOException | RuntimeException e) {
                // the registry, or the producer (it blocks up to max.block.ms for metadata): the next rows would wait
                // the same
                errors.put(row.id(), describe(e));
                infrastructureDown = true;
                break;
            }
        }

        long deadline = System.nanoTime() + sendTimeout.plus(ACK_GRACE).toNanos();
        List<Long> published = new ArrayList<>();
        for (Sent s : sent) {
            Row row = s.row();
            try {
                s.future().get(Math.max(1L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                if (!blocked.contains(row.aggregateId())) {
                    published.add(row.id());
                }
            } catch (ExecutionException e) {
                blocked.add(row.aggregateId());
                errors.put(row.id(), describe(e.getCause() == null ? e : e.getCause()));
                infrastructureDown = true;
            } catch (TimeoutException e) {
                blocked.add(row.aggregateId());
                errors.put(row.id(), "no acknowledgement from Kafka within " + sendTimeout);
                infrastructureDown = true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                // the rollback leaves every row unpublished: what Kafka already has is sent again later (at-least-once)
                throw new IllegalStateException("interrupted while waiting for Kafka", e);
            }
        }

        if (!published.isEmpty()) {
            jdbc.sql("""
                            update outbox_event
                               set published_at = now(), attempts = attempts + 1, last_error = null
                             where id in (:ids)
                            """).param("ids", published).update();
        }
        errors.forEach((id, error) ->
                jdbc.sql("""
                        update outbox_event set attempts = attempts + 1, last_error = :error where id = :id
                        """).param("error", error).param("id", id).update());

        return new BatchResult(rows.size(), published.size(), errors.size(), infrastructureDown);
    }

    private Future<?> send(Row row) throws IOException {
        SchemaLookup.Registered registered = schemas.latest(row.topic());
        byte[] value;
        Map<String, String> headers = new LinkedHashMap<>();
        try {
            value = AvroEvents.encode(registered.id(), registered.schema(), jsonObject(row.payload()));
            jsonObject(row.headers()).forEach((name, header) -> headers.put(name, String.valueOf(header)));
        } catch (AvroRuntimeException | ClassCastException e) {
            throw new InvalidEventException("the payload cannot be written with the schema of " + row.topic(), e);
        }
        return publisher.send(row.topic(), row.aggregateId(), value, headers);
    }

    @SuppressWarnings("unchecked") // the CHECK constraints of outbox_event make payload and headers JSON objects
    private Map<String, Object> jsonObject(String json) {
        try {
            return mapper.readValue(json, Map.class);
        } catch (RuntimeException e) {
            throw new InvalidEventException("the stored JSON cannot be read", e);
        }
    }

    /** The class and a short message of an exception, for {@code last_error} and the log: never the payload, it can hold personal data. */
    static String describe(Throwable e) {
        String message = e.getMessage();
        if (message != null && message.length() > 300) {
            message = message.substring(0, 300);
        }
        return e.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }
}
