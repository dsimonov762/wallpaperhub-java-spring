package dev.wallpaperhub.media.pipeline;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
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

    /** The queue of image-processing jobs: what is injected wherever a {@link JobQueue} is asked for without a name. */
    @Bean
    @Primary
    JobQueue jobQueue(StringRedisTemplate redis) {
        return new RedisJobQueue(redis);
    }

    /** The events that Kafka did not take, for the {@link EventRetryJob}. */
    @Bean("eventQueue")
    JobQueue eventQueue(StringRedisTemplate redis) {
        return new RedisJobQueue(redis, RedisJobQueue.EVENTS, RedisJobQueue.EVENTS_DEAD);
    }

    /** Moderation is a stub (README 10 step 6): everything passes. */
    @Bean
    Moderation moderation() {
        return (asset, overview) -> true;
    }
}
