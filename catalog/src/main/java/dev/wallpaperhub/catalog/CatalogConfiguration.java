package dev.wallpaperhub.catalog;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import dev.wallpaperhub.platform.management.ReadinessCheck;
import dev.wallpaperhub.platform.problem.ExceptionClassifier;
import java.time.Clock;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The MongoDB connection, its readiness check and the 503 for a database that cannot be reached. */
@Configuration(proxyBeanMethods = false)
class CatalogConfiguration {

    /** One clock for the service, so that tests can fix the time. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * The URI carries the password, so it is never logged. A dead database must fail a request (and {@code /health/ready}) within a few
     * seconds, not hang it: the driver's default of 30 s for the server selection is too patient.
     */
    @Bean(destroyMethod = "close")
    MongoClient mongoClient(@Value("${catalog.mongo.uri}") String uri) {
        MongoClientSettings settings = MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString(uri))
                .applyToClusterSettings(cluster -> cluster.serverSelectionTimeout(2, TimeUnit.SECONDS))
                .applyToSocketSettings(socket -> socket.connectTimeout(2, TimeUnit.SECONDS)
                        .readTimeout(5, TimeUnit.SECONDS))
                .build();
        return MongoClients.create(settings);
    }

    @Bean
    MongoDatabase catalogDatabase(MongoClient client, @Value("${catalog.mongo.database}") String database) {
        return client.getDatabase(database);
    }

    @Bean
    ReadinessCheck mongoReadiness(MongoDatabase database) {
        return new MongoReadiness(database);
    }

    @Bean
    ExceptionClassifier mongoExceptionClassifier() {
        return new MongoExceptionClassifier();
    }
}
