package dev.wallpaperhub.catalog.wallpaper;

import static dev.wallpaperhub.platform.kafka.consumer.EventReader.number;
import static dev.wallpaperhub.platform.kafka.consumer.EventReader.records;
import static dev.wallpaperhub.platform.kafka.consumer.EventReader.text;

import dev.wallpaperhub.catalog.media.MediaAsset;
import dev.wallpaperhub.platform.kafka.SchemaById;
import dev.wallpaperhub.platform.kafka.consumer.ConsumedEvents;
import dev.wallpaperhub.platform.kafka.consumer.EventHandler;
import dev.wallpaperhub.platform.kafka.consumer.EventReader;
import dev.wallpaperhub.platform.kafka.consumer.PermanentException;
import dev.wallpaperhub.platform.kafka.consumer.RetryableException;
import java.util.ArrayList;
import java.util.List;
import org.apache.avro.generic.GenericRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What catalog does for one {@code media.asset.processed.v1} or {@code media.asset.rejected.v1} (README 4.1 step 7): decode it (with the schema it was written
 * with), skip it unless the purpose is {@code WALLPAPER}, claim its id so that a second delivery is skipped, and tell {@link WallpaperService}, which changes
 * the wallpaper of the asset only while it is still {@code PENDING_MEDIA}. An event for an asset that has no wallpaper (yet) changes nothing: when the wallpaper is
 * created later it sees the asset READY. Failures are sorted for the consumer: {@link RetryableException} (the registry, Redis or the database failed) and
 * {@link PermanentException} (the event itself is wrong).
 */
class MediaEventHandler implements EventHandler {

    static final String PROCESSED = "media.asset.processed.v1";
    static final String REJECTED = "media.asset.rejected.v1";

    private static final Logger LOG = LoggerFactory.getLogger(MediaEventHandler.class);

    private final EventReader reader;
    private final WallpaperService wallpapers;

    MediaEventHandler(SchemaById schemas, ConsumedEvents consumed, WallpaperService wallpapers) {
        this.reader = new EventReader(schemas, consumed);
        this.wallpapers = wallpapers;
    }

    @Override
    public void handle(String topic, byte[] value, String eventIdHeader) {
        boolean processed = PROCESSED.equals(topic);
        if (!processed && !REJECTED.equals(topic)) {
            throw new PermanentException(
                    "an event of a topic that catalog does not consume: " + topic, new IllegalArgumentException(topic));
        }
        GenericRecord event = reader.decode(value);
        if (!"WALLPAPER".equals(text(event, "purpose"))) {
            return; // an avatar or a banner: account's business
        }
        String eventId = eventIdHeader != null ? eventIdHeader : text(event, "eventId");
        String assetId = text(event, "assetId");
        MediaAsset asset = processed ? processedAsset(event, assetId) : null;
        if (!reader.claim(eventId)) {
            LOG.info("event {} was handled already", eventId);
            return;
        }
        try {
            boolean changed = processed ? wallpapers.mediaProcessed(asset) : wallpapers.mediaRejected(assetId);
            LOG.info("event {} ({}): the wallpaper was {}", eventId, topic, changed ? "changed" : "left as it was");
        } catch (RuntimeException e) {
            reader.release(eventId);
            throw new RetryableException("the wallpaper of an asset could not be changed", e);
        }
    }

    /** The asset as media-service describes it once it is READY, made from the event. */
    private static MediaAsset processedAsset(GenericRecord event, String assetId) {
        List<MediaAsset.Variant> variants = new ArrayList<>();
        for (GenericRecord variant : records(event, "variants")) {
            variants.add(new MediaAsset.Variant(
                    text(variant, "kind"), text(variant, "url"), number(variant, "width"), number(variant, "height")));
        }
        if (variants.isEmpty()) {
            throw new PermanentException("the event has no variant", new IllegalArgumentException("variants"));
        }
        List<String> palette = new ArrayList<>();
        Object colours = event.hasField("palette") ? event.get("palette") : null;
        if (colours instanceof Iterable<?> list) {
            list.forEach(colour -> palette.add(colour.toString()));
        }
        return new MediaAsset(
                assetId,
                text(event, "ownerId"),
                "WALLPAPER",
                "READY",
                number(event, "width"),
                number(event, "height"),
                text(event, "blurhash"),
                palette,
                variants);
    }
}
