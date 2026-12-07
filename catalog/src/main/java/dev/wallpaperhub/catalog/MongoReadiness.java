package dev.wallpaperhub.catalog;

import com.mongodb.MongoException;
import com.mongodb.client.MongoDatabase;
import dev.wallpaperhub.platform.management.ReadinessCheck;
import org.bson.Document;

/** {@code /health/ready} is DOWN while MongoDB cannot be reached (the server selection waits at most 2 s, see {@link CatalogConfiguration}). */
class MongoReadiness implements ReadinessCheck {

    private final MongoDatabase database;

    MongoReadiness(MongoDatabase database) {
        this.database = database;
    }

    @Override
    public String name() {
        return "mongodb";
    }

    @Override
    public boolean ready() {
        try {
            database.runCommand(new Document("ping", 1));
            return true;
        } catch (MongoException e) {
            return false;
        }
    }
}
