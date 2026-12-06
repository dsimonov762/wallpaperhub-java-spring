package dev.wallpaperhub.platform.idempotency;

import java.util.regex.Pattern;

/** The value of an {@code Idempotency-Key} header: {@code IdempotencyKey} of common.yaml. */
public final class IdempotencyKey {

    private static final Pattern VALID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    /** The principal of an operation that is public (contracts/db-schema/redis/keys.yaml). */
    public static final String ANONYMOUS = "anon";

    private IdempotencyKey() {}

    public static boolean isValid(String key) {
        return key != null && VALID.matcher(key).matches();
    }
}
