package dev.wallpaperhub.notification.mail;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code notification.mail.*} in application.yml: the e-mail channel.
 *
 * @param enabled false: no mail is made and nothing is sent (the inbox works as before)
 * @param provider {@code smtp}; the HTTP API of a provider and the failover come with N4b
 * @param from the sender address of every mail
 * @param smtp the SMTP server (Mailpit locally)
 * @param pollInterval how often the worker looks for due jobs
 * @param batch the most jobs that the worker takes at once
 * @param lease how long a taken job is the worker's; after that another worker may take it (a crashed instance)
 * @param maxAttempts how many times a mail is tried before it goes to the dead-letter list
 * @param retryDelay the wait before the second try; it doubles with every further one
 */
@ConfigurationProperties("notification.mail")
public record MailProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("smtp") String provider,
        String from,
        Smtp smtp,
        @DefaultValue("500ms") Duration pollInterval,
        @DefaultValue("10") int batch,
        @DefaultValue("60s") Duration lease,
        @DefaultValue("5") int maxAttempts,
        @DefaultValue("10s") Duration retryDelay) {

    /**
     * The SMTP server and how long to wait for it.
     *
     * @param host the server; no default, a missing one fails the start
     * @param username empty: no login (Mailpit); else the login with STARTTLS
     * @param password never logged
     */
    public record Smtp(
            String host,
            @DefaultValue("1025") int port,
            @DefaultValue("") String username,
            @DefaultValue("") String password,
            @DefaultValue("2s") Duration connectTimeout,
            @DefaultValue("5s") Duration timeout) {}
}
