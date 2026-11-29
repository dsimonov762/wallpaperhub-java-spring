package dev.wallpaperhub.media;

import dev.wallpaperhub.platform.database.DatabaseSupport;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** The database readiness check and the 503 for an unreachable database come from the platform ({@link DatabaseSupport}). */
@Configuration(proxyBeanMethods = false)
@Import(DatabaseSupport.class)
@EnableConfigurationProperties(MediaProperties.class)
class MediaConfiguration {}
