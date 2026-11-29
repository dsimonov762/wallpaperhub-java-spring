package dev.wallpaperhub.platform.database;

import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * What every service with a PostgreSQL database needs: {@code /health/ready} that follows the database, and a database that cannot
 * be reached answered as {@code 503 upstream.unavailable}. A service opts in with {@code @Import(DatabaseSupport.class)}: the platform
 * itself does not know whether a service has a {@link DataSource}.
 */
@Configuration(proxyBeanMethods = false)
public class DatabaseSupport {

    @Bean
    DatabaseReadiness databaseReadiness(DataSource dataSource) {
        return new DatabaseReadiness(dataSource);
    }

    @Bean
    DatabaseExceptionClassifier databaseExceptionClassifier() {
        return new DatabaseExceptionClassifier();
    }
}
