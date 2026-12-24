package dev.wallpaperhub.notification.mail;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code notification.mail.*} in application.yml: the e-mail channel.
 *
 * @param enabled false: no mail is made and nothing is sent (the inbox works as before)
 * @param provider the first provider: {@code smtp} or {@code http}
 * @param failoverProvider the provider that takes over when the first fails ({@code smtp} or {@code http}, the other one); empty: none
 * @param from the sender address of every mail
 * @param smtp the SMTP server (Mailpit locally)
 * @param http the HTTP API of a mail provider
 * @param pollInterval how often the worker looks for due jobs
 * @param batch the most jobs that the worker takes at once
 * @param lease how long a taken job is the worker's; after that another worker may take it (a crashed instance)
 * @param giveUpAfter how old a mail may become while it is still tried; after that it goes to the dead-letter list (a provider that is down
 *     for hours delays the mails, it does not lose them)
 * @param retryDelay the wait before the second try; it doubles with every further one (a longer {@code Retry-After} wins)
 * @param maxRetryDelay the longest wait between two tries, whatever the doubling gives
 * @param breakerThreshold how many failures in a row stop a provider (with a failover configured)
 * @param breakerOpenFor how long a stopped provider is passed over before one trial
 */
@ConfigurationProperties("notification.mail")
public record MailProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("smtp") String provider,
        @DefaultValue("") String failoverProvider,
        String from,
        Smtp smtp,
        Http http,
        @DefaultValue("500ms") Duration pollInterval,
        @DefaultValue("10") int batch,
        @DefaultValue("60s") Duration lease,
        @DefaultValue("24h") Duration giveUpAfter,
        @DefaultValue("10s") Duration retryDelay,
        @DefaultValue("15m") Duration maxRetryDelay,
        @DefaultValue("5") int breakerThreshold,
        @DefaultValue("30s") Duration breakerOpenFor) {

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

    /**
     * The HTTP API of a provider (the format of SendGrid v3).
     *
     * @param url the endpoint that takes {@code POST} with the mail as JSON (application.yml: SendGrid unless {@code MAIL_HTTP_URL})
     * @param apiKey the bearer key, from the environment; never logged; required when this provider is used
     */
    public record Http(
            String url,
            @DefaultValue("") String apiKey,
            @DefaultValue("2s") Duration connectTimeout,
            @DefaultValue("5s") Duration timeout) {}
}
