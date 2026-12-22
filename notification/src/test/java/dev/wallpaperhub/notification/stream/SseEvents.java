package dev.wallpaperhub.notification.stream;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads what was written to a {@code text/event-stream} response: one map ({@code id}, {@code event}, {@code data}) per event. */
final class SseEvents {

    private SseEvents() {}

    static List<Map<String, String>> parse(String stream) {
        List<Map<String, String>> events = new ArrayList<>();
        for (String block : stream.split("\n\n", -1)) {
            Map<String, String> event = new LinkedHashMap<>();
            for (String line : block.split("\n", -1)) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String value = line.substring(colon + 1);
                    event.put(line.substring(0, colon), value.startsWith(" ") ? value.substring(1) : value);
                }
            }
            if (!event.isEmpty()) {
                events.add(event);
            }
        }
        return events;
    }

    /** The events of one kind, in order. */
    static List<Map<String, String>> named(String stream, String name) {
        return parse(stream).stream().filter(e -> name.equals(e.get("event"))).toList();
    }

    /** The ids of the {@code notification} events, in order. */
    static List<String> ids(String stream) {
        return named(stream, "notification").stream().map(e -> e.get("id")).toList();
    }
}
