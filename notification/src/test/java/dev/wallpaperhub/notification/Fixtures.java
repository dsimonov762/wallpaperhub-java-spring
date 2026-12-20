package dev.wallpaperhub.notification;

import dev.wallpaperhub.platform.problem.AppException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

/** What the tests of this service have in common: two users, a fixed clock, and how to read an {@link AppException}. */
public final class Fixtures {

    public static final String ALICE = "00000000-0000-4000-8000-0000000000a1";
    public static final String BOB = "00000000-0000-4000-8000-0000000000b2";
    public static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    private Fixtures() {}

    public static Clock clock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    /** An id of the form {@code ntf_} and 26 characters of a ULID; {@code n} is 0 to 999. */
    public static String id(int n) {
        return String.format("ntf_01HXZ3T7P2R5X8A1C4E7G0H%03d", n);
    }

    public static int status(Throwable failure) {
        return ((AppException) failure).status();
    }

    public static String code(Throwable failure) {
        return ((AppException) failure).code();
    }
}
