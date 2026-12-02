package dev.wallpaperhub.platform.kafka;

import java.io.IOException;
import org.apache.avro.Schema;

/**
 * The schema that an event was written with, found by the id in the first bytes of its value (the Confluent wire format). A consumer needs the schema of the
 * <em>writer</em>, which is not always the newest one.
 */
public interface SchemaById {

    Schema byId(int id) throws IOException;
}
