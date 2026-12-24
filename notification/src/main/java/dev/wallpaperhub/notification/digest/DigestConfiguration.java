package dev.wallpaperhub.notification.digest;

import dev.wallpaperhub.notification.account.UserDirectory;
import dev.wallpaperhub.notification.mail.MailComposer;
import dev.wallpaperhub.notification.mail.MailQueue;
import dev.wallpaperhub.notification.metrics.NotificationMetrics;
import dev.wallpaperhub.notification.preferences.PreferencesStore;
import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.lock.RedisLock;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import dev.wallpaperhub.platform.security.ClientCredentials;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import tools.jackson.databind.json.JsonMapper;

/** The weekly digest exists while {@code notification.digest.enabled} and {@code notification.mail.enabled} are on (a digest is a mail). */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties({CatalogProperties.class, DigestProperties.class})
@ConditionalOnProperty(
        prefix = "notification",
        name = {"digest.enabled", "mail.enabled"},
        havingValue = "true",
        matchIfMissing = true)
class DigestConfiguration {

    @Bean
    TrendingWallpapers trendingWallpapers(
            CatalogProperties properties,
            ClientCredentials credentials,
            JsonMapper mapper,
            NotificationMetrics metrics) {
        CircuitBreaker breaker =
                new CircuitBreaker(properties.breakerThreshold(), properties.breakerOpenFor(), System::nanoTime);
        metrics.watchBreaker("catalog", breaker::state);
        return new HttpTrendingWallpapers(properties, credentials, mapper, breaker);
    }

    @Bean
    DigestRecipients digestRecipients(StringRedisTemplate redis) {
        return new RedisDigestRecipients(redis);
    }

    @Bean
    DigestJob digestJob(
            TrendingWallpapers trending,
            DigestRecipients recipients,
            PreferencesStore preferences,
            UserDirectory users,
            MailComposer composer,
            MailQueue queue,
            Messages messages,
            DigestProperties properties,
            Clock clock) {
        return new DigestJob(trending, recipients, preferences, users, composer, queue, messages, properties, clock);
    }

    /** The lock of the jobs ({@code lock:{job}}, README 11), on the Redis of this service. */
    @Bean
    RedisLock redisLock(StringRedisTemplate redis) {
        return new RedisLock(redis);
    }

    @Bean(destroyMethod = "close")
    DigestSchedule digestSchedule(RedisLock lock, DigestJob job, DigestProperties properties) {
        // not a bean: a ScheduledExecutorService bean would replace the scheduler of @Scheduled
        ScheduledExecutorService retries = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "digest-retry");
            thread.setDaemon(true);
            return thread;
        });
        return new DigestSchedule(lock, job, properties, retries);
    }
}
