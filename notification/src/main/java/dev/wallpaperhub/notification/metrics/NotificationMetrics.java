package dev.wallpaperhub.notification.metrics;

import dev.wallpaperhub.notification.mail.MailObserver;
import dev.wallpaperhub.notification.mail.MailQueue;
import dev.wallpaperhub.notification.stream.ConnectionGauge;
import dev.wallpaperhub.platform.kafka.consumer.ConsumerLag;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.LongUpDownCounter;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.metrics.ObservableLongMeasurement;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The metrics of notification-service named in docs/OBSERVABILITY.md, through the OpenTelemetry API (the Java agent provides the SDK and
 * exports them; without it they are no-ops). The OpenTelemetry names make the Prometheus names the dashboards use:
 *
 * <ul>
 *   <li>{@code emails.sent{template,status}} is {@code emails_sent_total}: one count per try of the worker, {@code sent} when the provider
 *       took the mail and {@code failed} when it did not (a mail that is tried five times and then taken counts four failed and one sent);
 *   <li>{@code sse.connections.active} is {@code sse_connections_active}: the open push connections of this instance, the SSE streams and
 *       the WebSockets together (both are the same live channel, and a dashboard that showed only one would show half of the load);
 *   <li>{@code circuit.breaker.state{name}} is {@code circuit_breaker_state}: 0 closed, 1 half open, 2 open, for the mail providers {@code
 *       smtp} and {@code http} (only with a failover provider: a single provider has no breaker);
 *   <li>{@code kafka.consumer.lag{group,topic}} is {@code kafka_consumer_lag} ({@link ConsumerLag});
 *   <li>{@code email.queue.depth{state}} is {@code email_queue_depth}, not in the table of the document: {@code pending} are the mails that
 *       wait or are being sent, {@code dead} the mails on the dead-letter list (they wait for a person: see notification/ops).
 * </ul>
 *
 * Label values come from small fixed sets: the template is the event ({@code welcome}, {@code wallpaper-published}, {@code
 * wallpaper-moderated.APPROVED}, ...), never a user id or an address.
 */
@Component
public class NotificationMetrics implements ConnectionGauge, MailObserver {

    private static final AttributeKey<String> NAME = AttributeKey.stringKey("name");
    private static final AttributeKey<String> TEMPLATE = AttributeKey.stringKey("template");
    private static final AttributeKey<String> STATUS = AttributeKey.stringKey("status");
    private static final AttributeKey<String> STATE = AttributeKey.stringKey("state");

    private final Map<String, IntSupplier> breakers = new ConcurrentHashMap<>();
    private final MailQueue queue;
    private final ConsumerLag lags;
    private final LongCounter emails;
    private final LongUpDownCounter connections;

    @Autowired
    public NotificationMetrics(MailQueue queue) {
        this(GlobalOpenTelemetry.get(), queue);
    }

    public NotificationMetrics(OpenTelemetry telemetry, MailQueue queue) {
        this.queue = queue;
        Meter meter = telemetry.getMeter("dev.wallpaperhub.notification");
        this.emails = meter.counterBuilder("emails.sent")
                .setUnit("{email}")
                .setDescription("Tries to hand an e-mail to the provider, by the event and the outcome")
                .build();
        this.connections = meter.upDownCounterBuilder("sse.connections.active")
                .setUnit("{connection}")
                .setDescription("Open push connections (SSE streams and WebSockets) of this instance")
                .build();
        meter.gaugeBuilder("circuit.breaker.state")
                .ofLongs()
                .setUnit("{state}")
                .setDescription("State of a circuit breaker: 0 closed, 1 half open, 2 open")
                .buildWithCallback(this::observeBreakers);
        meter.gaugeBuilder("email.queue.depth")
                .ofLongs()
                .setUnit("{email}")
                .setDescription("E-mails in the queue: pending (waiting or being sent) and dead (given up)")
                .buildWithCallback(this::observeQueue);
        this.lags = new ConsumerLag(meter);
    }

    @Override
    public void opened() {
        connections.add(1);
    }

    @Override
    public void closed() {
        connections.add(-1);
    }

    @Override
    public void tried(String template, boolean sent) {
        emails.add(1, Attributes.of(TEMPLATE, template, STATUS, sent ? "sent" : "failed"));
    }

    /** Reports the state of a circuit breaker under its name (see {@code CircuitBreaker#state()}). */
    public void watchBreaker(String name, IntSupplier state) {
        breakers.put(name, state);
    }

    /** The consumer reports how far it is behind on one topic (the sum over its partitions). */
    public void consumerLag(String group, String topic, long messages) {
        lags.lag(group, topic, messages);
    }

    private void observeBreakers(ObservableLongMeasurement measurement) {
        for (Map.Entry<String, IntSupplier> breaker : breakers.entrySet()) {
            measurement.record(breaker.getValue().getAsInt(), Attributes.of(NAME, breaker.getKey()));
        }
    }

    private void observeQueue(ObservableLongMeasurement measurement) {
        try {
            measurement.record(queue.depth(), Attributes.of(STATE, "pending"));
            measurement.record(queue.deadLetters(), Attributes.of(STATE, "dead"));
        } catch (RuntimeException e) {
            // Redis does not answer: there is no number to report, and the readout of the other metrics must go on
        }
    }
}
