package dev.wallpaperhub.platform.kafka.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.wallpaperhub.platform.kafka.EventPublisher;
import dev.wallpaperhub.platform.kafka.consumer.DlqReplay.Options;
import dev.wallpaperhub.platform.kafka.consumer.DlqReplay.Result;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Which dead letters are chosen, and what is handed to the retry topic. No broker: the source and the publisher are test doubles. */
class DlqReplayTest {

    private static final String TOPIC = "account.user.registered.v1";
    private static final String DLQ = TOPIC + ".dlq";
    private static final Instant NOW = Instant.parse("2026-12-28T12:00:00Z");
    private static final Instant OUTAGE = Instant.parse("2026-12-28T09:00:00Z");
    private static final byte[] VALUE = {0, 0, 0, 0, 7, 1, 2, 3};

    /** One record that was handed to the producer. */
    @SuppressWarnings("ArrayRecordComponent") // a test double: the bytes are only read
    record Sent(String topic, String key, byte[] value, Map<String, String> headers) {}

    private static final class RecordingPublisher implements EventPublisher {

        final List<Sent> sent = new ArrayList<>();
        boolean refuses;

        @Override
        public Future<?> send(String topic, String key, byte[] value, Map<String, String> headers) {
            if (refuses) {
                return CompletableFuture.failedFuture(new KafkaException("not enough replicas"));
            }
            sent.add(new Sent(topic, key, value, Map.copyOf(headers)));
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void probe(String topic) {
            // not used by the tests
        }

        @Override
        public void close() {
            // nothing to close
        }
    }

    private final List<ConsumerRecord<byte[], byte[]>> deadLetters = new ArrayList<>();
    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();
    private RecordingPublisher publisher;
    private DlqReplay replay;

    @BeforeEach
    void setUp() {
        publisher = new RecordingPublisher();
        PrintStream out = new PrintStream(printed, true, StandardCharsets.UTF_8);
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        replay = new DlqReplay(topic -> List.copyOf(deadLetters), publisher, clock, Duration.ofSeconds(1), out);
    }

    private String output() {
        return printed.toString(StandardCharsets.UTF_8);
    }

    private static Options options(String group, String eventId, Instant since, int limit, boolean replayIt) {
        return new Options(TOPIC, group, eventId, since, limit, replayIt);
    }

    /** A dead letter: what {@link RetryingConsumer} writes to {@code <topic>.dlq}, written at {@code at}. */
    private void deadLetter(long offset, String eventId, String group, Instant at) {
        RecordHeaders headers = new RecordHeaders();
        headers.add("event-id", eventId.getBytes(StandardCharsets.UTF_8));
        headers.add("consumer-group", group.getBytes(StandardCharsets.UTF_8));
        headers.add("source-topic", (TOPIC + ".retry.2").getBytes(StandardCharsets.UTF_8));
        headers.add("error", "registry down".getBytes(StandardCharsets.UTF_8));
        headers.add("retry-after", "1766923200000".getBytes(StandardCharsets.UTF_8));
        byte[] key = ("user-" + offset).getBytes(StandardCharsets.UTF_8);
        deadLetters.add(new ConsumerRecord<>(
                DLQ,
                0,
                offset,
                at.toEpochMilli(),
                TimestampType.CREATE_TIME,
                key.length,
                VALUE.length,
                key,
                VALUE,
                headers,
                Optional.empty()));
    }

    @Test
    void withoutReplayTheRecordsAreOnlyListed() {
        deadLetter(0, "evt-1", "notification", NOW);

        Result result = replay.run(options(null, null, null, 100, false));

        assertThat(result).isEqualTo(new Result(1, 1, 0));
        assertThat(publisher.sent).isEmpty();
        assertThat(output())
                .contains("1 record(s) in " + DLQ, "event-id=evt-1", "group=notification")
                .contains("error=registry down", "nothing was sent");
    }

    @Test
    void aReplayedRecordGoesToTheFirstRetryTopicWithItsKeyValueAndHeaders() {
        deadLetter(4, "evt-1", "notification", NOW);

        Result result = replay.run(options(null, null, null, 100, true));

        assertThat(result).isEqualTo(new Result(1, 1, 1));
        assertThat(publisher.sent).hasSize(1);
        Sent sent = publisher.sent.get(0);
        assertThat(sent.topic()).isEqualTo(TOPIC + ".retry.1");
        assertThat(sent.key()).isEqualTo("user-4");
        assertThat(sent.value()).isEqualTo(VALUE);
        assertThat(sent.headers())
                .containsEntry("event-id", "evt-1")
                .containsEntry("consumer-group", "notification")
                .containsEntry(DlqReplay.REPLAYED_FROM, DLQ + "@0:4")
                .containsEntry(DlqReplay.REPLAYED_AT, Long.toString(NOW.toEpochMilli()))
                .doesNotContainKey("retry-after");
    }

    @Test
    void onlyTheRecordsOfTheGroupThatIsAskedFor() {
        deadLetter(0, "evt-1", "notification", NOW);
        deadLetter(1, "evt-2", "catalog", NOW);
        deadLetter(2, "evt-3", "notification", NOW);

        Result result = replay.run(options("notification", null, null, 100, true));

        assertThat(result).isEqualTo(new Result(3, 2, 2));
        assertThat(publisher.sent).extracting(Sent::key).containsExactly("user-0", "user-2");
    }

    @Test
    void oneEventById() {
        deadLetter(0, "evt-1", "notification", NOW);
        deadLetter(1, "evt-2", "notification", NOW);

        Result result = replay.run(options(null, "evt-2", null, 100, true));

        assertThat(result).isEqualTo(new Result(2, 1, 1));
        assertThat(publisher.sent.get(0).headers()).containsEntry("event-id", "evt-2");
    }

    @Test
    void onlyWhatDiedSinceTheOutageBegan() {
        deadLetter(0, "evt-old", "notification", OUTAGE.minusSeconds(3600));
        deadLetter(1, "evt-in", "notification", OUTAGE.plusSeconds(60));
        deadLetter(2, "evt-edge", "notification", OUTAGE);

        Result result = replay.run(options(null, null, OUTAGE, 100, true));

        assertThat(result).isEqualTo(new Result(3, 2, 2));
        assertThat(publisher.sent).extracting(Sent::key).containsExactly("user-2", "user-1");
    }

    @Test
    void theLimitTakesTheOldestFirst() {
        deadLetter(0, "evt-1", "notification", NOW);
        deadLetter(1, "evt-2", "notification", NOW);
        deadLetter(2, "evt-3", "notification", NOW);

        Result result = replay.run(options(null, null, null, 2, true));

        assertThat(result).isEqualTo(new Result(3, 2, 2));
        assertThat(publisher.sent).extracting(Sent::key).containsExactly("user-0", "user-1");
    }

    @Test
    void theOldestIsChosenByTimeAndNotByTheOrderOfReading() {
        deadLetter(0, "evt-later", "notification", NOW);
        deadLetter(1, "evt-first", "notification", OUTAGE); // read second, as from another partition

        replay.run(options(null, null, null, 1, true));

        assertThat(publisher.sent).extracting(Sent::key).containsExactly("user-1");
    }

    @Test
    void anEmptyDeadLetterTopicIsNotAnError() {
        Result result = replay.run(options(null, null, null, 100, true));

        assertThat(result).isEqualTo(new Result(0, 0, 0));
        assertThat(publisher.sent).isEmpty();
    }

    @Test
    void whenTheBrokerRefusesItStopsAndSaysHowFarItGot() {
        deadLetter(0, "evt-1", "notification", NOW);
        deadLetter(1, "evt-2", "notification", NOW);
        publisher.refuses = true;

        assertThatThrownBy(() -> replay.run(options(null, null, null, 100, true)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("retry.1");
        assertThat(output()).contains("stopped after 0 of 2 record(s)");
    }

    @Test
    void aMistypedOptionIsRefusedInsteadOfIgnored() {
        String[] args = {"--topic", "account.user.registered.v1", "--evnt-id", "x", "--replay"};

        assertThatThrownBy(() -> DlqReplay.parse(args))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("unknown option --evnt-id");
    }
}
