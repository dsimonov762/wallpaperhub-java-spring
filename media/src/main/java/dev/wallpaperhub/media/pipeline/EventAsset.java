package dev.wallpaperhub.media.pipeline;

import java.time.Instant;
import java.util.UUID;

/**
 * The columns of a finished asset that its Kafka event is made of; {@code palette} is the jsonb as text, {@code version} counts the changes of the row
 * (so it names one transition, which is what the id of the event is made of).
 */
record EventAsset(
        String id,
        UUID ownerId,
        String purpose,
        String status,
        Integer width,
        Integer height,
        String blurhash,
        String palette,
        String rejectReason,
        long version,
        Instant updatedAt) {}
