package dev.wallpaperhub.notification.mail;

import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Tries the providers in order, each behind its own circuit breaker: a provider that fails for a reason that can pass (it does not
 * answer, it is busy) is passed over for the next one, and after {@code threshold} failures in a row it is not asked at all until the
 * breaker lets a trial through. A mail that a provider refuses for good (an address that is wrong) is not passed on: the next provider
 * would say the same, and the provider is working. When no provider takes the mail the failure is retryable, with the longest wait
 * that a provider asked for, so the queue tries again later (all providers down is a delay, not a loss).
 */
public final class FailoverMailSender implements MailSender {

    /** A provider, its name for the log, and its breaker. */
    public record Provider(String name, MailSender sender, CircuitBreaker breaker) {}

    private static final Logger LOG = LoggerFactory.getLogger(FailoverMailSender.class);

    private final List<Provider> providers;

    public FailoverMailSender(List<Provider> providers) {
        this.providers = List.copyOf(providers);
    }

    @Override
    public void send(MailJob job) {
        Duration wait = Duration.ZERO;
        boolean asked = false;
        for (int i = 0; i < providers.size(); i++) {
            Provider provider = providers.get(i);
            if (!provider.breaker().allow()) {
                LOG.info("mail {}: provider {} is passed over (its breaker is open)", job.id(), provider.name());
                continue;
            }
            asked = true;
            try {
                provider.sender().send(job);
            } catch (MailFailure failure) {
                if (!failure.retryable()) {
                    provider.breaker().success();
                    throw failure;
                }
                provider.breaker().failure();
                Duration requested = failure.retryAfter();
                wait = requested.compareTo(wait) > 0 ? requested : wait;
                LOG.warn("mail {}: provider {} failed: {}", job.id(), provider.name(), failure.getMessage());
                continue;
            } catch (RuntimeException e) {
                provider.breaker().failure();
                String kind = e.getClass().getSimpleName();
                LOG.warn("mail {}: provider {} failed unexpectedly: {}", job.id(), provider.name(), kind);
                continue;
            }
            provider.breaker().success();
            if (i > 0) {
                LOG.info("mail {} went out through the fallback provider {}", job.id(), provider.name());
            }
            return;
        }
        String why = asked ? "no provider took the mail" : "no provider is available (all breakers are open)";
        throw new MailFailure(why, true, wait, null);
    }
}
