package dev.wallpaperhub.notification.mail;

import dev.wallpaperhub.notification.metrics.NotificationMetrics;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import tools.jackson.databind.json.JsonMapper;

/** The e-mail channel: the queue, the composer, and (unless {@code notification.mail.enabled=false}) the SMTP sender and the worker. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MailProperties.class)
class MailConfiguration {

    @Bean
    MailComposer mailComposer(Messages messages, Clock clock) {
        return new MailComposer(messages, clock);
    }

    @Bean
    @ConditionalOnProperty(prefix = "notification.mail", name = "enabled", havingValue = "true", matchIfMissing = true)
    MailQueue mailQueue(StringRedisTemplate redis, JsonMapper mapper, Clock clock) {
        return new RedisMailQueue(redis, mapper, clock);
    }

    @Bean
    @ConditionalOnProperty(prefix = "notification.mail", name = "enabled", havingValue = "false")
    MailQueue disabledMailQueue() {
        return new DisabledMailQueue();
    }

    /**
     * The first provider, and the second one behind a circuit breaker each when {@code failover-provider} is set. The providers are
     * built here and are no beans: a {@code JavaMailSender} bean would bring Spring Boot's mail health check and settings with it.
     */
    @Bean
    @ConditionalOnProperty(prefix = "notification.mail", name = "enabled", havingValue = "true", matchIfMissing = true)
    MailSender emailSender(MailProperties properties, JsonMapper mapper, NotificationMetrics metrics) {
        String first = properties.provider();
        String second = properties.failoverProvider();
        MailSender primary = provider(first, properties, mapper);
        if (second.isBlank()) {
            return primary;
        }
        if (second.equals(first)) {
            throw new IllegalStateException("MAIL_FAILOVER_PROVIDER is the same as MAIL_PROVIDER: " + first);
        }
        MailSender fallback = provider(second, properties, mapper);
        FailoverMailSender.Provider one = guarded(first, primary, properties, metrics);
        FailoverMailSender.Provider two = guarded(second, fallback, properties, metrics);
        return new FailoverMailSender(List.of(one, two));
    }

    private static FailoverMailSender.Provider guarded(
            String name, MailSender sender, MailProperties properties, NotificationMetrics metrics) {
        int threshold = properties.breakerThreshold();
        Duration openFor = properties.breakerOpenFor();
        CircuitBreaker breaker = new CircuitBreaker(threshold, openFor, System::nanoTime);
        metrics.watchBreaker(name, breaker::state);
        return new FailoverMailSender.Provider(name, sender, breaker);
    }

    private static MailSender provider(String name, MailProperties properties, JsonMapper mapper) {
        return switch (name) {
            case "smtp" -> smtp(properties);
            case "http" -> http(properties, mapper);
            default -> throw new IllegalStateException("a mail provider is smtp or http, not " + name);
        };
    }

    private static MailSender http(MailProperties properties, JsonMapper mapper) {
        MailProperties.Http http = properties.http();
        if (http.apiKey().isBlank()) {
            throw new IllegalStateException("the http mail provider needs MAIL_HTTP_API_KEY");
        }
        Duration connect = http.connectTimeout();
        HttpClient client = HttpClient.newBuilder().connectTimeout(connect).build();
        URI url = URI.create(http.url());
        return new HttpMailSender(client, url, http.apiKey(), properties.from(), http.timeout(), mapper);
    }

    private static MailSender smtp(MailProperties properties) {
        MailProperties.Smtp smtp = properties.smtp();
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(smtp.host());
        sender.setPort(smtp.port());
        sender.setProtocol("smtp");
        sender.setDefaultEncoding("UTF-8");
        Properties mail = sender.getJavaMailProperties();
        long connect = smtp.connectTimeout().toMillis();
        long timeout = smtp.timeout().toMillis();
        mail.setProperty("mail.smtp.connectiontimeout", Long.toString(connect));
        mail.setProperty("mail.smtp.timeout", Long.toString(timeout));
        mail.setProperty("mail.smtp.writetimeout", Long.toString(timeout));
        if (!smtp.username().isBlank()) {
            sender.setUsername(smtp.username());
            sender.setPassword(smtp.password());
            mail.setProperty("mail.smtp.auth", "true");
            mail.setProperty("mail.smtp.starttls.enable", "true");
        }
        return new SmtpMailSender(sender, properties.from());
    }

    /**
     * The scheduler is not a bean on purpose (a bean of type {@code Executor} makes Spring Boot leave out its own {@code
     * applicationTaskExecutor}); one daemon thread, it ends with the worker.
     */
    @Bean(initMethod = "start", destroyMethod = "close")
    @ConditionalOnProperty(prefix = "notification.mail", name = "enabled", havingValue = "true", matchIfMissing = true)
    MailWorker mailWorker(
            MailQueue queue, MailSender sender, MailProperties properties, Clock clock, NotificationMetrics metrics) {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "mail-worker");
            thread.setDaemon(true);
            return thread;
        });
        return new MailWorker(queue, sender, properties, scheduler, clock, metrics);
    }
}
