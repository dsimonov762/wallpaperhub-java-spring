package dev.wallpaperhub.account.media;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MediaProperties.class)
class MediaConfiguration {

    @Bean
    MediaClient mediaClient(MediaProperties properties, JsonMapper mapper) {
        return new HttpMediaClient(properties, mapper);
    }
}
