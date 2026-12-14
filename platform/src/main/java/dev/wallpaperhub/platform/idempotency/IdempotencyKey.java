package dev.wallpaperhub.platform.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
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

    /** The identity of a request as it is stored under the key: the SHA-256 of what the request asks for, in hex. */
    public static String requestHash(String identity) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java platform", e);
        }
    }
}
