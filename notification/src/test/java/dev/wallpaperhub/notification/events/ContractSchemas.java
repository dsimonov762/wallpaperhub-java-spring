package dev.wallpaperhub.notification.events;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.avro.Schema;

/** The Avro schemas of the vendored contract: what schema-registry-init registers, so what the consumer finds in Schema Registry. */
final class ContractSchemas {

    private ContractSchemas() {}

    /** The schema of a topic; surefire runs in the module directory, contracts/ is in the repository root. */
    static Schema schema(String topic) {
        try {
            return new Schema.Parser().parse(Files.readString(Path.of("..", "contracts", "avro", topic + ".avsc")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
