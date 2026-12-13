package dev.wallpaperhub.catalog.wallpaper;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.CreateCollectionOptions;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.ValidationOptions;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.bson.Document;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.mongodb.MongoDBContainer;

/**
 * One MongoDB for the tests of this module, started on first use and removed by Testcontainers when the JVM ends. Collections,
 * validators and indexes are the contract's own ({@code contracts/db-schema/mongo/catalog.json}): the tests never define a schema of
 * their own (AGENTS.md rule 5), so a document that the real collection would refuse fails here too.
 */
public final class MongoSupport {

    // the version of the template's docker-compose.yml
    private static final String IMAGE = "mongo:9.0.8";
    // surefire runs in the module directory; contracts/ is in the repository root
    private static final Path SPEC = Path.of("..", "contracts", "db-schema", "mongo", "catalog.json")
            .toAbsolutePath()
            .normalize();

    private static MongoDBContainer mongo;
    private static MongoClient client;

    private MongoSupport() {}

    public static boolean dockerAvailable() {
        // Docker Desktop sometimes answers late, and a test that finds no Docker skips itself without a word: ask again
        // first
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                if (DockerClientFactory.instance().isDockerAvailable()) {
                    return true;
                }
            } catch (RuntimeException e) {
                // not available this time
            }
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /** A database with the collections of the contract, empty: it is made again for every call. */
    public static synchronized MongoDatabase freshDatabase() {
        if (mongo == null) {
            mongo = new MongoDBContainer(IMAGE);
            // a container that starts but never answers is replaced: three attempts of 30 s each (it answers within
            // seconds or not at all)
            mongo.withStartupAttempts(3).withStartupTimeout(Duration.ofSeconds(30));
            mongo.start();
            client = MongoClients.create(mongo.getConnectionString());
        }
        MongoDatabase database = client.getDatabase("catalog_test");
        database.drop();
        Document collections = spec().get("collections", Document.class);
        for (String name : List.of("wallpapers", "favorites")) {
            Document collection = collections.get(name, Document.class);
            Document validator = collection.get("validator", Document.class);
            ValidationOptions validation = new ValidationOptions().validator(validator);
            database.createCollection(name, new CreateCollectionOptions().validationOptions(validation));
            for (Document index : collection.getList("indexes", Document.class)) {
                IndexOptions options = new IndexOptions().name(index.getString("name"));
                options.unique(Boolean.TRUE.equals(index.getBoolean("unique")));
                if (index.containsKey("weights")) {
                    options.weights(index.get("weights", Document.class));
                    options.defaultLanguage(index.getString("default_language"));
                }
                database.getCollection(name).createIndex(index.get("key", Document.class), options);
            }
        }
        return database;
    }

    private static Document spec() {
        try {
            return Document.parse(Files.readString(SPEC));
        } catch (IOException e) {
            throw new UncheckedIOException("the contract of the catalog database cannot be read", e);
        }
    }
}
