package dev.wallpaperhub.account.outbox;

import java.io.IOException;
import org.apache.avro.Schema;

/** Where the Avro schema of a topic comes from: Schema Registry in the service, a fixed answer in the tests. */
public interface SchemaLookup {

    /** The newest schema of the subject {@code <topic>-value} (TopicNameStrategy) and the id that the registry gave it. */
    Registered latest(String topic) throws IOException;

    record Registered(int id, Schema schema) {}
}
