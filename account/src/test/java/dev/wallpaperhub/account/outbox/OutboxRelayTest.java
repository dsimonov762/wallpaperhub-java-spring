package dev.wallpaperhub.account.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.account.user.PostgresSupport;
import dev.wallpaperhub.platform.kafka.SchemaLookup;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * One batch of the relay on a real PostgreSQL (the schema of contracts/db-schema, trigger and indexes included) and a fake broker:
 * what is published and marked, what stays, what blocks what, and that locked rows are skipped. No Spring context: the relay is
 * plain code over a JdbcClient and a transaction template.
 */
@EnabledIf("dev.wallpaperhub.account.user.PostgresSupport#dockerAvailable")
class OutboxRelayTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant AT = Instant.parse("2026-01-02T03:04:05.678Z");
    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID BOB = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final int SCHEMA_ID = 7;

    private DataSource dataSource;
    private JdbcClient jdbc;
    private TransactionTemplate transaction;
    private FakePublisher broker;
    private OutboxRelay relay;

    @BeforeEach
    void setUp() {
        dataSource = PostgresSupport.dataSource();
        jdbc = JdbcClient.create(dataSource);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        jdbc.sql("delete from outbox_event").update();
        broker = new FakePublisher();
        relay = relay(topic -> new SchemaLookup.Registered(SCHEMA_ID, ContractSchemas.schema(topic)), 100);
    }

    private OutboxRelay relay(SchemaLookup schemas, int batchSize) {
        return new OutboxRelay(jdbc, transaction, schemas, broker, JSON, batchSize, Duration.ofSeconds(5));
    }

    /** What the service does when it changes a user: the writer inserts in the transaction of the change. */
    private UUID add(OutboxMessage message) {
        OutboxWriter writer = new OutboxWriter(jdbc, JSON);
        transaction.executeWithoutResult(status -> writer.add(message));
        return message.eventId();
    }

    private UUID profileUpdated(UUID user, String displayName) {
        return add(UserEvents.profileUpdated(UUID.randomUUID(), user, "user", displayName, null, AT));
    }

    private Map<String, Object> row(UUID eventId) {
        return jdbc.sql("select published_at, attempts, last_error from outbox_event where event_id = :id")
                .param("id", eventId)
                .query()
                .singleRow();
    }

    private boolean published(UUID eventId) {
        return row(eventId).get("published_at") != null;
    }

    @Test
    void publishesInOrderAndMarksTheRows() {
        UUID first = profileUpdated(ALICE, "Alice");
        UUID second = add(UserEvents.deleted(UUID.randomUUID(), BOB, AT));
        UUID third = profileUpdated(ALICE, "Alice B.");

        OutboxRelay.BatchResult result = relay.publishBatch();

        assertThat(result).isEqualTo(new OutboxRelay.BatchResult(3, 3, 0, false));
        assertThat(broker.sent)
                .extracting(FakePublisher.Sent::eventId)
                .containsExactly(first.toString(), second.toString(), third.toString());
        FakePublisher.Sent sent = broker.sent.get(0);
        assertThat(sent.topic()).isEqualTo(UserEvents.PROFILE_UPDATED_TOPIC);
        assertThat(sent.key()).isEqualTo(ALICE.toString()); // the aggregate id: one user, one partition
        assertThat(sent.value().get(0)).isZero();
        assertThat(sent.value().get(4)).isEqualTo((byte) SCHEMA_ID);
        assertThat(sent.headers()).containsKeys("event-id");
        assertThat(broker.sent.get(1).topic()).isEqualTo(UserEvents.DELETED_TOPIC);
        for (UUID id : List.of(first, second, third)) {
            assertThat(row(id)).containsEntry("attempts", 1).containsEntry("last_error", null);
            assertThat(published(id)).isTrue();
        }
        assertThat(relay.publishBatch().selected()).isZero(); // nothing is published twice
        assertThat(broker.sent).hasSize(3);
    }

    @Test
    void anEmptyOutboxIsNotAFailure() {
        assertThat(relay.publishBatch()).isEqualTo(new OutboxRelay.BatchResult(0, 0, 0, false));
    }

    @Test
    void aBatchIsAtMostBatchSizeRows() {
        profileUpdated(ALICE, "a");
        profileUpdated(BOB, "b");
        profileUpdated(UUID.randomUUID(), "c");

        OutboxRelay.BatchResult result = relay(
                        topic -> new SchemaLookup.Registered(SCHEMA_ID, ContractSchemas.schema(topic)), 2)
                .publishBatch();

        assertThat(result.selected()).isEqualTo(2);
        assertThat(result.published()).isEqualTo(2);
    }

    @Test
    void aRefusedEventStaysAndHoldsBackItsSuccessorsButNotOtherUsers() {
        UUID refused = profileUpdated(ALICE, "Alice");
        UUID other = profileUpdated(BOB, "Bob");
        UUID successor = profileUpdated(ALICE, "Alice B.");
        broker.rejected.add(refused.toString());

        OutboxRelay.BatchResult result = relay.publishBatch();

        assertThat(result.published()).isEqualTo(1);
        assertThat(result.failed()).isEqualTo(1);
        assertThat(published(other)).isTrue();
        assertThat(published(refused)).isFalse();
        assertThat(published(successor))
                .isFalse(); // acknowledged by the broker, but not marked: it must follow `refused`
        assertThat(row(refused)).containsEntry("attempts", 1);
        assertThat(row(refused).get("last_error").toString()).contains("rejected by the broker");
        assertThat(row(successor)).containsEntry("attempts", 0);

        // the broker recovers: the oldest event goes first, then its successor
        broker.rejected.clear();
        broker.sent.clear();
        OutboxRelay.BatchResult retry = relay.publishBatch();

        assertThat(retry.published()).isEqualTo(2);
        assertThat(broker.sent)
                .extracting(FakePublisher.Sent::eventId)
                .containsExactly(refused.toString(), successor.toString());
        assertThat(row(refused)).containsEntry("attempts", 2).containsEntry("last_error", null);
    }

    @Test
    void anUnreachableBrokerEndsTheBatchAndLosesNothing() {
        UUID first = profileUpdated(ALICE, "Alice");
        UUID second = profileUpdated(BOB, "Bob");
        broker.unreachable = true;

        OutboxRelay.BatchResult result = relay.publishBatch();

        assertThat(result.infrastructureDown()).isTrue();
        assertThat(result.published()).isZero();
        assertThat(result.failed()).isEqualTo(1); // one attempt: the rest would have waited for the same timeout
        assertThat(published(first)).isFalse();
        assertThat(published(second)).isFalse();
        assertThat(row(second)).containsEntry("attempts", 0);

        broker.unreachable = false;
        assertThat(relay.publishBatch().published()).isEqualTo(2);
    }

    @Test
    void aRegistryThatCannotBeReachedEndsTheBatchToo() {
        UUID id = profileUpdated(ALICE, "Alice");
        OutboxRelay noRegistry = relay(
                topic -> {
                    throw new IOException("Schema Registry is down");
                },
                100);

        OutboxRelay.BatchResult result = noRegistry.publishBatch();

        assertThat(result.infrastructureDown()).isTrue();
        assertThat(published(id)).isFalse();
        assertThat(row(id).get("last_error").toString()).contains("Schema Registry is down");
        assertThat(broker.sent).isEmpty();
    }

    @Test
    void anEventThatDoesNotFitItsSchemaBlocksOnlyItsOwnUser() {
        UUID good = profileUpdated(BOB, "Bob");
        UUID badEventId = UUID.randomUUID();
        jdbc.sql("""
                        insert into outbox_event (event_id, aggregate_type, aggregate_id, event_type, topic, payload)
                        values (:id, 'user', :user, 'UserDeleted', 'account.user.deleted.v1', cast(:payload as jsonb))
                        """)
                .param("id", badEventId)
                .param("user", ALICE.toString())
                .param("payload", "{\"eventId\":\"x\"}") // no userId, no occurredAt
                .update();

        OutboxRelay.BatchResult result = relay.publishBatch();

        assertThat(result.published()).isEqualTo(1);
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.infrastructureDown()).isFalse(); // retrying cannot help, and the broker is fine
        assertThat(published(good)).isTrue();
        assertThat(published(badEventId)).isFalse();
        assertThat(row(badEventId).get("last_error").toString())
                .contains("InvalidEventException")
                .contains("userId");
    }

    @Test
    void rowsThatAnotherRelayHoldsAreSkipped() throws SQLException {
        UUID id = profileUpdated(ALICE, "Alice");

        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            other.createStatement().execute("select id from outbox_event where published_at is null for update");

            assertThat(relay.publishBatch().selected()).isZero(); // no waiting for the lock, no second publication
            assertThat(broker.sent).isEmpty();

            other.rollback();
        }

        assertThat(relay.publishBatch().published()).isEqualTo(1);
        assertThat(published(id)).isTrue();
    }

    @Test
    void theMetricsSeeThePendingRowsAndTheirAge() {
        profileUpdated(ALICE, "Alice");
        profileUpdated(BOB, "Bob");
        jdbc.sql("update outbox_event set created_at = now() - interval '90 seconds'")
                .update();

        OutboxMetrics.Snapshot pending = new OutboxMetrics(jdbc, Clock.systemUTC()).snapshot();

        assertThat(pending.pending()).isEqualTo(2);
        assertThat(pending.oldestAgeSeconds()).isBetween(89.0, 150.0);

        relay.publishBatch();
        OutboxMetrics.Snapshot drained = new OutboxMetrics(jdbc, Clock.systemUTC()).snapshot();

        assertThat(drained.pending()).isZero();
        assertThat(drained.oldestAgeSeconds()).isZero();
    }
}
