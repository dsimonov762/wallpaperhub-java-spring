package dev.wallpaperhub.media.pipeline;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The parts of the pipeline that are chosen, not scanned: the image codec and the moderation hook. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(PipelineProperties.class)
class PipelineConfiguration {

    @Bean
    ImageCodec imageCodec(PipelineProperties properties) {
        return new VipsImageCodec(properties.toolTimeout());
    }

    /** Moderation is a stub (README 10 step 6): everything passes. */
    @Bean
    Moderation moderation() {
        return (asset, overview) -> true;
    }
}
