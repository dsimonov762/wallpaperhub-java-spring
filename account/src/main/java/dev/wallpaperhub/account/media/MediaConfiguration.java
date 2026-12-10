package dev.wallpaperhub.account.media;

import dev.wallpaperhub.account.metrics.AccountMetrics;
import dev.wallpaperhub.platform.resilience.CircuitBreaker;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MediaProperties.class)
class MediaConfiguration {

    @Bean
    MediaClient mediaClient(MediaProperties properties, JsonMapper mapper, AccountMetrics metrics) {
        CircuitBreaker breaker =
                new CircuitBreaker(properties.breakerThreshold(), properties.breakerOpenFor(), System::nanoTime);
        metrics.watchBreaker("media", breaker::state);
        return new HttpMediaClient(properties, mapper, breaker);
    }
}
