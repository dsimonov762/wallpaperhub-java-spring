package dev.wallpaperhub.account.outbox;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.avro.Schema;

/** The Avro schemas of the vendored contract: what schema-registry-init registers, so what the relay finds in Schema Registry. */
public final class ContractSchemas {

    private ContractSchemas() {}

    /** The schema text of a topic; surefire runs in the module directory, contracts/ is in the repository root. */
    public static String text(String topic) {
        try {
            return Files.readString(Path.of("..", "contracts", "avro", topic + ".avsc"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Schema schema(String topic) {
        return new Schema.Parser().parse(text(topic));
    }
}
