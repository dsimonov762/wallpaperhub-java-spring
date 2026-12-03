package dev.wallpaperhub.media.metrics;

import dev.wallpaperhub.media.pipeline.JobQueue;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The metrics of media-service, with the two queues of the pipeline wired in as gauges. */
@Configuration(proxyBeanMethods = false)
class MetricsConfiguration {

    @Bean
    MediaMetrics mediaMetrics(JobQueue jobQueue, @Qualifier("eventQueue") JobQueue eventQueue) {
        MediaMetrics metrics = new MediaMetrics();
        metrics.watchQueue("process", jobQueue::depth);
        metrics.watchQueue("events", eventQueue::depth);
        metrics.watchOutbox(eventQueue::depth);
        return metrics;
    }
}
