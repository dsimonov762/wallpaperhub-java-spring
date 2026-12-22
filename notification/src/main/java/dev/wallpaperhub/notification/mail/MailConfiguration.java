package dev.wallpaperhub.notification.mail;

import dev.wallpaperhub.platform.i18n.Messages;
import java.time.Clock;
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
    MailComposer mailComposer(Messages messages) {
        return new MailComposer(messages);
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

    /** The sender is built here and is no bean: a {@code JavaMailSender} bean would bring Spring Boot's mail health check and settings with it. */
    @Bean
    @ConditionalOnProperty(prefix = "notification.mail", name = "enabled", havingValue = "true", matchIfMissing = true)
    MailSender smtpMailSender(MailProperties properties) {
        if (!"smtp".equals(properties.provider())) {
            throw new IllegalStateException("MAIL_PROVIDER must be smtp, not " + properties.provider());
        }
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
    MailWorker mailWorker(MailQueue queue, MailSender sender, MailProperties properties) {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "mail-worker");
            thread.setDaemon(true);
            return thread;
        });
        return new MailWorker(queue, sender, properties, scheduler);
    }
}
