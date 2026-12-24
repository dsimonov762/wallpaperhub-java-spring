package dev.wallpaperhub.notification.digest;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code notification.digest.*} in application.yml.
 *
 * @param enabled false: the job does not exist (nothing is scheduled)
 * @param cron when the job runs, a Spring cron expression of six fields (the default is Monday 09:00)
 * @param zone the time zone of {@code cron}
 * @param items how many wallpapers the digest shows
 * @param lockFor how long {@code lock:digest} is held after a run starts; it is not released, so a second instance whose timer fires a
 *     moment later skips the run (a digest that stopped half way is not started again before the next week: its mails are idempotent
 *     per week, so a person may remove the lock and run it again)
 */
@ConfigurationProperties("notification.digest")
public record DigestProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("0 0 9 * * MON") String cron,
        @DefaultValue("UTC") String zone,
        @DefaultValue("5") int items,
        @DefaultValue("1h") Duration lockFor) {}
