package dev.wallpaperhub.media.pipeline;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Remembers which assets were announced and what state they were in at that moment (the transaction must have committed by then). */
final class RecordingEvents implements AssetEvents {

    /** {@code id:STATUS}, in the order of the calls. */
    final List<String> announced = new ArrayList<>();

    private final Function<String, String> statusOf;

    RecordingEvents(Function<String, String> statusOf) {
        this.statusOf = statusOf;
    }

    @Override
    public void finished(String assetId) {
        announced.add(assetId + ":" + statusOf.apply(assetId));
    }

    @Override
    public void deliver(String assetId) {
        throw new UnsupportedOperationException("not used by these tests");
    }
}
