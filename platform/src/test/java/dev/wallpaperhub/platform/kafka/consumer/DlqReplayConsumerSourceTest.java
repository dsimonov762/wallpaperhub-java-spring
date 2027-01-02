package dev.wallpaperhub.platform.kafka.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** The reading of a whole dead-letter topic with a consumer that has no group: where it starts, where it stops. */
class DlqReplayConsumerSourceTest {

    private static final String DLQ = "account.user.registered.v1.dlq";
    private static final TopicPartition P0 = new TopicPartition(DLQ, 0);
    private static final TopicPartition P1 = new TopicPartition(DLQ, 1);

    private Consumer<byte[], byte[]> consumer;
    private DlqReplay.ConsumerSource source;
    /** What the consumer has read so far, per partition: the offset of the next record. */
    private final Map<TopicPartition, Long> positions = new HashMap<>();
    /** What the next polls return, one entry per poll; when it is empty a poll returns no records. */
    private final Deque<ConsumerRecords<byte[], byte[]>> polls = new ArrayDeque<>();

    private int pollCount;

    private final Logger replayLogger = (Logger) LoggerFactory.getLogger(DlqReplay.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @SuppressWarnings("unchecked") // a mock of a generic interface
    @BeforeEach
    void setUp() {
        consumer = mock(Consumer.class);
        source = new DlqReplay.ConsumerSource(consumer);
        PartitionInfo first = new PartitionInfo(DLQ, 0, null, null, null);
        PartitionInfo second = new PartitionInfo(DLQ, 1, null, null, null);
        when(consumer.partitionsFor(any(), any(Duration.class))).thenReturn(List.of(first, second));
        when(consumer.position(any(TopicPartition.class), any(Duration.class)))
                .thenAnswer(invocation -> positions.getOrDefault(invocation.<TopicPartition>getArgument(0), 0L));
        when(consumer.poll(any(Duration.class))).thenAnswer(invocation -> {
            pollCount++;
            ConsumerRecords<byte[], byte[]> next = polls.poll();
            if (next == null) {
                return ConsumerRecords.<byte[], byte[]>empty();
            }
            for (ConsumerRecord<byte[], byte[]> record : next) {
                positions.merge(new TopicPartition(record.topic(), record.partition()), record.offset() + 1, Math::max);
            }
            return next;
        });
    }

    @BeforeEach
    void captureTheLog() {
        logs.start();
        replayLogger.addAppender(logs);
    }

    @AfterEach
    void releaseTheLog() {
        replayLogger.detachAppender(logs);
    }

    private void endsAt(long partition0, long partition1) {
        when(consumer.endOffsets(any(), any(Duration.class))).thenReturn(Map.of(P0, partition0, P1, partition1));
    }

    private static ConsumerRecord<byte[], byte[]> record(int partition, long offset) {
        return new ConsumerRecord<>(DLQ, partition, offset, new byte[] {1}, new byte[] {2});
    }

    @SuppressWarnings("unchecked") // a mock of a generic class
    private static ConsumerRecords<byte[], byte[]> batchOf(List<ConsumerRecord<byte[], byte[]>> records) {
        ConsumerRecords<byte[], byte[]> batch = mock(ConsumerRecords.class);
        when(batch.iterator()).thenAnswer(invocation -> records.iterator());
        when(batch.isEmpty()).thenReturn(records.isEmpty());
        return batch;
    }

    private void poll(List<ConsumerRecord<byte[], byte[]>> records) {
        polls.add(batchOf(records));
    }

    private void pollNothing(int times) {
        for (int i = 0; i < times; i++) {
            poll(List.of());
        }
    }

    private static List<String> where(List<ConsumerRecord<byte[], byte[]>> records) {
        List<String> positions = new ArrayList<>();
        for (ConsumerRecord<byte[], byte[]> record : records) {
            positions.add(record.partition() + ":" + record.offset());
        }
        return positions;
    }

    @Test
    void everyPartitionIsReadFromTheBeginningUpToTheEndThatItHadAtTheStart() {
        endsAt(2, 1);
        poll(List.of(record(0, 0), record(1, 0)));
        poll(List.of(record(0, 1)));

        List<ConsumerRecord<byte[], byte[]>> records = source.readAll(DLQ);

        assertThat(where(records)).containsExactlyInAnyOrder("0:0", "1:0", "0:1");
        verify(consumer).assign(List.of(P0, P1));
        verify(consumer).seekToBeginning(List.of(P0, P1));
        verify(consumer, times(2)).poll(any(Duration.class));
    }

    @Test
    void recordsThatCameAfterTheStartAreNotTaken() {
        endsAt(1, 0);
        poll(List.of(record(0, 0), record(0, 1), record(0, 2)));

        assertThat(where(source.readAll(DLQ))).containsExactly("0:0");
    }

    @Test
    void anEmptyTopicIsNotPolled() {
        endsAt(0, 0);

        assertThat(source.readAll(DLQ)).isEmpty();
        verify(consumer, never()).poll(any(Duration.class));
    }

    @Test
    void aTopicThatDoesNotExistIsAnError() {
        when(consumer.partitionsFor(any(), any(Duration.class))).thenReturn(null);

        assertThatThrownBy(() -> source.readAll(DLQ))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(DLQ)
                .hasMessageContaining("does not exist");
        verify(consumer, never()).assign(any());
    }

    @Test
    void aTopicWithoutPartitionsIsAnError() {
        when(consumer.partitionsFor(any(), any(Duration.class))).thenReturn(List.of());

        assertThatThrownBy(() -> source.readAll(DLQ)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void itGivesUpWhenThirtyPollsInARowReturnNothing() {
        endsAt(5, 0); // records that retention has deleted since: the position never gets there

        assertThat(source.readAll(DLQ)).isEmpty();
        assertThat(pollCount).isEqualTo(30);
    }

    @Test
    void givingUpIsSaidWithTheNumberOfRecordsRead() {
        endsAt(2, 0);
        poll(List.of(record(0, 0)));

        source.readAll(DLQ);

        assertThat(logs.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).contains(DLQ).contains("1 record(s) read");
        });
    }

    @Test
    void aTopicReadToItsEndGivesNoWarning() {
        endsAt(1, 0);
        poll(List.of(record(0, 0)));

        source.readAll(DLQ);

        assertThat(logs.list).isEmpty();
    }

    @Test
    void aPollWithRecordsStartsTheCountOfEmptyPollsAgain() {
        endsAt(2, 0);
        pollNothing(29);
        poll(List.of(record(0, 0)));
        pollNothing(29);
        poll(List.of(record(0, 1)));

        assertThat(where(source.readAll(DLQ))).containsExactly("0:0", "0:1");
        assertThat(pollCount).isEqualTo(60);
    }
}
